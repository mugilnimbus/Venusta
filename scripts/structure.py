"""Check that the code follows the component map in docs/architecture/components.toml.

    uv run python scripts/structure.py                  report every new violation
    uv run python scripts/structure.py --list           show every component and what it really uses
    uv run python scripts/structure.py --record         existing project, once: record today's violations
    uv run python scripts/structure.py --shrink         remove recorded violations that are now fixed

Reads imports in Python, Kotlin, Java, JavaScript, TypeScript, Svelte, C, and C++.
It cannot see calls made by reflection, by dependency injection by name, or over a network.
Function size is measured in Python only. Code outside settings.source is reported,
except tests, scripts, docs, spikes, benchmarks, and tool configuration.

Exit code 0: the code follows the map. 1: it does not. 2: the map is missing or wrong.
Needs Python 3.11+ and git.
"""
import argparse
import ast
import posixpath
import re
import subprocess
import sys
import tomllib
from collections import defaultdict
from pathlib import Path

MAP = "docs/architecture/components.toml"
RECORD = "docs/architecture/known-violations.txt"
PYTHON, JVM = {".py"}, {".kt", ".java"}
WEB = {".js", ".mjs", ".jsx", ".ts", ".tsx", ".svelte"}
NATIVE = {".c", ".cc", ".cpp", ".cxx", ".h", ".hh", ".hpp"}
CODE = PYTHON | JVM | WEB | NATIVE
SUPPORT = {"scripts", "docs", "tests", "test", "androidTest", "e2e", "bench", "spikes"}     # folders that hold no product code

PACKAGE = re.compile(r"^\s*package\s+([\w.]+)", re.MULTILINE)
JVM_IMPORT = re.compile(r"^\s*import\s+(?:static\s+)?([\w.]+)", re.MULTILINE)
JVM_NAME = re.compile(
    r"^(?:@\w+(?:\([^)]*\))?\s+)*(?:(?:public|internal|private|abstract|open|sealed|data|enum|value|inline|suspend|final|"
    r"const|lateinit|operator|infix|annotation|tailrec|fun(?=\s+interface))\s+)*"
    r"(?:class|interface|object|typealias|val|var|fun|record|enum)\s+(?:<[^>]+>\s*)?(?:[\w<>?,. ]+\.)?(\w+)", re.MULTILINE)
WEB_IMPORT = re.compile(r"""(?:\bfrom\s*|\bimport\s*\(?\s*|\brequire\s*\(\s*)["']([^"']+)["']""")
INCLUDE = re.compile(r'^\s*#\s*include\s*"([^"]+)"', re.MULTILINE)


class MapError(Exception):
    """The component map cannot be used."""


def as_list(value) -> list:
    return value if isinstance(value, list) else [value]


def clean(path: str) -> str:
    return posixpath.normpath(path.replace("\\", "/"))


def inside(path: str, folder: str) -> bool:
    return folder == "." or path == folder or path.startswith(folder + "/")


def is_support(path: str) -> bool:
    """Code that belongs to no component: tests, tools, and configuration."""
    *folders, name = path.split("/")
    return bool(SUPPORT & set(folders)) or ".config." in name or name == "conftest.py"


class ComponentMap:
    def __init__(self, data: dict):
        settings = data.get("settings", {})
        self.source = [clean(p) for p in as_list(settings.get("source", "src"))]
        self.ignore = [clean(p) for p in as_list(settings.get("ignore", []))]
        self.aliases = {k: clean(v) for k, v in settings.get("aliases", {}).items()}
        self.max_file = settings.get("max_file_lines", 500)
        self.max_function = settings.get("max_function_lines", 60)
        self.components = data.get("components", {})
        self.future = data.get("future", [])
        if not self.components:
            raise MapError(f"{MAP} has no components")
        self.folders = {}
        for name, c in self.components.items():
            for field in ("owns", "folder"):
                if not c.get(field):
                    raise MapError(f"component {name} has no \"{field}\"")
            for folder in map(clean, as_list(c["folder"])):
                if folder in self.folders:
                    raise MapError(f"{folder} belongs to both {self.folders[folder]} and {name}")
                self.folders[folder] = name
        for name in self.components:
            for used in self.uses(name):
                if used not in self.components:
                    raise MapError(f"component {name} uses {used}, which is not in the map")
        for feature in self.future:
            for used in feature.get("changes", []):
                if used not in self.components:
                    raise MapError(f"future feature \"{feature.get('feature')}\" changes {used}, which is not in the map")
        cycle = self.cycle()
        if cycle:
            raise MapError("components use each other in a circle: " + " -> ".join(cycle))

    def uses(self, name: str) -> list:
        """What a component may use. "*" is for the composition root, which wires everything together."""
        uses = self.components[name].get("uses", [])
        return [c for c in self.components if c != name] if "*" in uses else uses

    def owner(self, path: str):
        found = [f for f in self.folders if inside(path, f)]
        return self.folders[max(found, key=len)] if found else None

    def is_public(self, name: str, path: str) -> bool:
        public = self.components[name].get("public")
        return not public or any(inside(path, clean(p)) for p in as_list(public))

    def cycle(self):
        done, stack = set(), []

        def visit(name):
            if name in stack:
                return stack[stack.index(name):] + [name]
            if name in done:
                return None
            stack.append(name)
            for used in self.uses(name):
                if found := visit(used):
                    return found
            stack.pop()
            done.add(name)
            return None

        for name in self.components:
            if found := visit(name):
                return found
        return None


class Code:
    """Every source file, and which file each import points to."""

    def __init__(self, root: Path, cmap: ComponentMap):
        self.cmap = cmap
        listed = subprocess.run(
            ["git", "-C", str(root), "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
            capture_output=True, check=True).stdout.decode("utf-8", "replace").split("\0")
        self.text, self.outside = {}, []
        for path in sorted(set(filter(None, listed))):
            if (Path(path).suffix not in CODE or any(inside(path, i) for i in cmap.ignore)
                    or not (root / path).is_file()):
                continue
            if any(inside(path, s) for s in cmap.source):
                self.text[path] = (root / path).read_text(encoding="utf-8", errors="replace")
            elif not is_support(path):
                self.outside.append(path)
        self.modules, self.packages, self.names = {}, defaultdict(set), defaultdict(set)
        self.by_name, self.unknown = defaultdict(list), set()
        for path, text in self.text.items():
            suffix = Path(path).suffix
            self.by_name[posixpath.basename(path)].append(path)
            if suffix in PYTHON:
                for source in cmap.source:
                    if inside(path, source):
                        rel = path if source == "." else path[len(source) + 1:]
                        self.modules[re.sub(r"(/__init__)?\.py$", "", rel).replace("/", ".")] = path
            elif suffix in JVM and (match := PACKAGE.search(text)):
                self.packages[match.group(1)].add(path)
                for name in JVM_NAME.findall(text):
                    self.names[f"{match.group(1)}.{name}"].add(path)

    def imports(self, path: str):
        """Yield (target file, imported name) for each import of the project's own code."""
        suffix, text = Path(path).suffix, self.text[path]
        if suffix in PYTHON:
            yield from self._python(path, text)
        elif suffix in JVM:
            for name in JVM_IMPORT.findall(text):
                yield from ((target, name) for target in self._jvm(name))
        elif suffix in WEB:
            for name in WEB_IMPORT.findall(text):
                if target := self._web(path, name):
                    yield target, name
        else:
            for name in INCLUDE.findall(text):
                if target := self._native(path, name):
                    yield target, name

    def _python(self, path: str, text: str):
        try:
            tree = ast.parse(text)
        except SyntaxError:
            return
        here = next((m for m, p in self.modules.items() if p == path), "").split(".")
        if not path.endswith("__init__.py"):
            here = here[:-1]
        for node in ast.walk(tree):
            if isinstance(node, ast.Import):
                for alias in node.names:
                    if target := self._module(alias.name):
                        yield target, alias.name
            elif isinstance(node, ast.ImportFrom):
                base = here[:len(here) - node.level + 1] if node.level else []
                module = ".".join(base + ([node.module] if node.module else []))
                for alias in node.names:
                    if target := self.modules.get(f"{module}.{alias.name}") or self._module(module):
                        yield target, alias.name

    def _module(self, name: str):
        while name:
            if name in self.modules:
                return self.modules[name]
            name = name.rpartition(".")[0]
        return None

    def _jvm(self, name: str) -> set:
        if name.endswith("."):                              # a wildcard import: every file in the package
            return self.packages.get(name[:-1], set())
        parts = name.split(".")
        for end in range(len(parts), 0, -1):
            key = ".".join(parts[:end])
            if key in self.names:
                return self.names[key]
            if key in self.packages:                        # generated code, such as R and BuildConfig on Android
                self.unknown.add(name)
                break
        return set()

    def _web(self, path: str, name: str):
        if name.startswith("."):
            base = clean(posixpath.join(posixpath.dirname(path), name))
        else:
            alias = next((a for a in sorted(self.cmap.aliases, key=len, reverse=True)
                          if name == a or name.startswith(a.rstrip("/") + "/")), None)
            if alias is None:
                return None
            base = clean(self.cmap.aliases[alias] + "/" + name[len(alias.rstrip("/")):])
        bare = re.sub(r"\.(js|mjs|jsx)$", "", base)     # TypeScript imports name the .js file
        for start in (base, bare):
            for end in ("", ".ts", ".tsx", ".js", ".mjs", ".jsx", ".svelte", "/index.ts", "/index.tsx", "/index.js"):
                if start + end in self.text:
                    return start + end
        return None

    def _native(self, path: str, name: str):
        for start in [posixpath.dirname(path), *self.cmap.source]:
            if (target := clean(posixpath.join(start, name))) in self.text:
                return target
        same = self.by_name.get(posixpath.basename(name), [])
        return same[0] if len(same) == 1 else None


def used_by_component(cmap: ComponentMap, code: Code) -> dict:
    """Map (component, used component) to the lines of evidence."""
    found = defaultdict(set)
    for path in code.text:
        owner = cmap.owner(path)
        for target, name in code.imports(path):
            other = cmap.owner(target)
            if owner and other and owner != other:
                found[owner, other].add((path, target, name))
    return found


def violations(root: Path, cmap: ComponentMap, code: Code) -> dict:
    """Map each violation to its size: 1, or a line count for the two size rules."""
    found = {f"not-checked {path}": 1 for path in code.outside}
    for path in code.text:
        if cmap.owner(path) is None:
            found[f"no-owner {path}"] = 1
    for name, c in cmap.components.items():
        if c.get("status") != "planned":
            for folder in map(clean, as_list(c["folder"])):
                if not (root / folder).exists():
                    found[f"missing-folder {name} {folder}"] = 1
    for package, paths in code.packages.items():
        owners = sorted({cmap.owner(p) for p in paths} - {None})
        if len(owners) > 1:                 # code in one package needs no import, so this check cannot see it
            found[f"shared-package {package} {'+'.join(owners)}"] = 1
    for (owner, other), evidence in used_by_component(cmap, code).items():
        for path, target, name in evidence:
            if other not in cmap.uses(owner):
                found[f"not-allowed {owner}->{other} {path}"] = 1
            elif not cmap.is_public(other, target):
                found[f"private-file {owner}->{other} {path} {target}"] = 1
            if path.endswith(".py") and re.match(r"_[^_]", name):
                found[f"private-name {owner}->{other} {path} {name}"] = 1
    for path, text in code.text.items():
        lines = len(text.splitlines())
        if lines > cmap.max_file:
            found[f"long-file {path}"] = lines
        if path.endswith(".py"):
            try:
                tree = ast.parse(text)
            except SyntaxError:
                found[f"syntax-error {path}"] = 1
                continue
            for function, size in functions(tree):
                if size > cmap.max_function:
                    found[f"long-function {path} {function}"] = size
    return found


def functions(tree: ast.AST, prefix: str = ""):
    for node in ast.iter_child_nodes(tree):
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
            yield prefix + node.name, node.end_lineno - node.lineno + 1
        name = f"{prefix}{node.name}." if hasattr(node, "name") and isinstance(node, (
            ast.ClassDef, ast.FunctionDef, ast.AsyncFunctionDef)) else prefix
        yield from functions(node, name)


ADVICE = {
    "not-checked": "is outside settings.source, so no rule checks it. Add its folder to source, or to ignore if it is not product code",
    "no-owner": "belongs to no component. Move it, delete it, or add its component to the map first",
    "missing-folder": "is in the map but not in the code. Remove it from the map, or set status = \"planned\"",
    "shared-package": "is one package shared by several components. Give each component its own package",
    "not-allowed": "is not allowed by the map. The rule may be in the wrong component",
    "private-file": "uses a file that is not public. Use the public interface",
    "private-name": "uses a private name. Use the public interface",
    "long-file": "lines is too long. Split it by responsibility",
    "long-function": "lines is too long. Split it by step",
    "syntax-error": "cannot be read",
}


def read_record(path: Path) -> dict:
    if not path.is_file():
        return {}
    record = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.strip() and not line.startswith("#"):
            size, _, key = line.partition(" ")
            record[key] = int(size)
    return record


def write_record(path: Path, record: dict) -> None:
    head = ("# Violations that existed when the component map was adopted. This list may only get shorter.\n"
            "# Each line: size, rule, place. Written by scripts/structure.py.\n")
    path.write_text(head + "".join(f"{n} {k}\n" for k, n in sorted(record.items())), encoding="utf-8", newline="\n")


def show(found: dict) -> None:
    groups = defaultdict(list)
    for key, size in sorted(found.items()):
        rule, _, place = key.partition(" ")
        groups[rule].append(f"{place}: {size}" if rule.startswith("long") else place)
    for rule, places in groups.items():
        print(f"\n{rule}: {ADVICE[rule]} ({len(places)})")
        for place in places[:20]:
            print(f"  {place}")
        if len(places) > 20:
            print(f"  ... and {len(places) - 20} more")


def show_components(cmap: ComponentMap, code: Code) -> None:
    used = used_by_component(cmap, code)
    for name, c in cmap.components.items():
        files = [p for p in code.text if cmap.owner(p) == name]
        real = sorted(other for owner, other in used if owner == name)
        print(f"{name}: {len(files)} files, {sum(len(code.text[f].splitlines()) for f in files)} lines")
        print(f"  owns: {c['owns']}")
        print(f"  uses: {', '.join(real) or 'nothing'}")
        spare = [] if "*" in c.get("uses", []) else sorted(set(cmap.uses(name)) - set(real))
        if spare and c.get("status") != "planned":
            print(f"  allowed but not used: {', '.join(spare)}")
    if code.unknown:
        print(f"Not found in the code, so not checked: {', '.join(sorted(code.unknown))}")


def has_product_code(root: Path) -> bool:
    listed = subprocess.run(["git", "-C", str(root), "ls-files", "--cached", "--others", "--exclude-standard"],
                            capture_output=True, text=True, check=True).stdout.splitlines()
    return any(Path(p).suffix in CODE and not is_support(p) for p in listed)


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parent.parent, help="project folder")
    group = parser.add_mutually_exclusive_group()
    for option in ("list", "record", "shrink"):
        group.add_argument(f"--{option}", action="store_true")
    args = parser.parse_args(argv)
    record_path = args.root / RECORD
    try:
        with open(args.root / MAP, "rb") as file:
            cmap = ComponentMap(tomllib.load(file))
        code = Code(args.root, cmap)
        if not code.text:
            if any(c.get("status") != "planned" for c in cmap.components.values()):
                raise MapError(f"no source files in {', '.join(cmap.source)}. Set settings.source")
            if not code.outside:
                print("The map is valid. No code exists yet.")
                return 0
    except FileNotFoundError:
        if not has_product_code(args.root):
            print("No component map and no code yet. Plan the components before the first code.")
            return 0
        print(f"{MAP} is missing. Plan the components first (architecture skill).")
        return 2
    except (MapError, tomllib.TOMLDecodeError) as error:
        print(f"The component map is wrong: {error}")
        return 2

    if args.list:
        show_components(cmap, code)
        return 0
    found, record = violations(args.root, cmap, code), read_record(record_path)
    if args.record:
        if record_path.exists():
            print(f"{RECORD} exists. It may only get shorter: fix the violation, or use --shrink.")
            return 2
        write_record(record_path, found)
        print(f"Recorded {len(found)} violations in {RECORD}.")
        return 0
    fixed = {k for k in record if k not in found}
    if args.shrink:
        write_record(record_path, {k: min(n, found[k]) for k, n in record.items() if k in found})
        print(f"Removed {len(fixed)} fixed violations.")
        return 0
    new = {k: n for k, n in found.items() if n > record.get(k, 0)}
    if new:
        show(new)
    known = len(found) - len(new)
    print(f"\nStructure: {len(cmap.components)} components, {len(code.text)} files, "
          f"{len(new)} new violations, {known} recorded" + (f", {len(fixed)} fixed (run --shrink)" if fixed else ""))
    return 1 if new else 0


if __name__ == "__main__":
    sys.exit(main())
