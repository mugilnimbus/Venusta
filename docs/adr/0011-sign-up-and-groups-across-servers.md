# ADR 0011: Sign-up by invitation, and groups shared across servers

| Field | Value |
|---|---|
| Status | Accepted |
| Version | Unreleased |
| Requirements | US-008, US-014, US-021, R-07, R-21, R-23, R-104, NFR-006 |
| Changes | ADR 0004: a server can have group guest accounts |
| Design | The `server.api` and `phone.sync` parts of the [architecture model](../architecture/index.html) |

## Context

Three kinds of people use one Venusta server:

| Case | Who | Needs |
|---|---|---|
| Owner | The person who runs the server for their own phones | Sync of every record, backups, server AI, the dashboard |
| Friend on the owner's server | A person with no server of their own | Shared groups with the owner. Optionally, sync and backups of their own ledger |
| Friend with their own server | A person who runs their own Venusta server | Shared groups with the owner. Their own records stay on their own server |

| Force | Detail |
|---|---|
| Constraint | The server is private: only devices on the owner's Tailscale network reach it (ADR 0004) |
| Constraint | Personal records go only to the user's own server (NFR-006) |
| Problem | A phone had one server and one session. A group on another server could not be joined without signing out |
| Problem | Two servers cannot share one group without a protocol between servers |

## Decision

| Part | Choice |
|---|---|
| Sign-up | By invitation only. The owner's first account comes from a dashboard or command-line invitation. Any full user can invite a new full user (one use, 72 hours) |
| Group invitation | One use, from a group administrator. The QR holds the server address and the code |
| Home server of a group | A group lives on the server of the person who created it. Every member's group changes go to that server only |
| Group guest | A new account kind, `GROUP_GUEST`. It is created with a group invitation, not a server invitation, and is joined to that group in the same transaction |
| Guest limits | A guest can sync only groups the server already hosts. It cannot sync personal records, create groups, invite users, or use server AI. It is never the server owner and gets no owner alerts |
| Phone | Keeps its main session, plus one encrypted session for each group server. A sync pushes and pulls the main server, then each group server. A group server keeps its own pull cursor and gives only group records |
| Network | The owner shares their server with the friend's Tailscale account (Tailscale node sharing). Tailscale access stays the owner's decision |
| Leaving | Leaving a group server signs out there and removes its groups from the phone. The records stay on that server |

How each case signs up:

| Case | Steps |
|---|---|
| Owner | `venusta.py setup --tailscale`, then the dashboard invitation QR, then **Scan Venusta QR** on the phone |
| Friend on the owner's server, groups only | The owner shares the server in Tailscale, then shows a group invitation QR. The friend scans it and chooses a username and password: this makes a group guest |
| Friend on the owner's server, full account | The owner shares the server, then makes a user invitation in **Sync & backup → Invite a new user**. The friend scans it, creates a full account, and joins groups with group QRs |
| Friend with their own server | The owner shares the server, then shows a group invitation QR. The friend's phone stays signed in to its own server and adds a group guest account on the owner's server |

## Alternatives

| Option | Rejected because |
|---|---|
| Open sign-up | Anyone on the network could fill the owner's disk and use server AI |
| Server-to-server sync (federation) | Needs a signed protocol, trust between servers, and conflict rules across two change logs. Too large for the value; each server would also have to reach the other |
| Copy the group to both servers | Two sources of truth for one group; edits on both sides conflict |
| Sign out and sign in to the other server | Loses the user's own sync while they share a group |
| Full account on the other server for each friend | Gives the friend more than they need: personal sync, invitations and server AI on someone else's server |

## Consequences

| Effect | Detail |
|---|---|
| Good | Each person's personal records stay on their own server or phone |
| Good | No new protocol between servers; a group server uses the same sync API |
| Good | A phone with no server of its own can still share groups |
| Cost | The friend has one more username and password, for the owner's server |
| Cost | The owner must share their server in Tailscale with each friend |
| Cost | A sync talks to more than one server; one offline group server does not stop the others |
