-- A group guest has an account on this server only to share groups that it hosts. Its personal records stay on
-- its own server, so it cannot sync personal records, create groups, invite new users or use server AI.
ALTER TABLE users ADD COLUMN kind TEXT NOT NULL DEFAULT 'FULL' CHECK (kind IN ('FULL', 'GROUP_GUEST'));
