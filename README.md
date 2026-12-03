# P2P Chat

A decentralised, self-hosted, 1-to-1 messaging application. Every participant runs their own
node (a Spring Boot service plus a private PostgreSQL database). Nodes find each other by
gossip and talk directly over HTTP. There is no central server, discovery broker or shared
datastore. The design targets small networks (up to 50 members) and favours reliability and
security over throughput.

- Design overview: [ARCHITECTURE.md](ARCHITECTURE.md)
- Stack: Java 17+, Spring Boot 3.5, Maven, PostgreSQL 16, Flyway, Ed25519 (JDK built-in), BCrypt

## Quick start: run a node

Requires Docker with Compose v2.

```
./start.sh
```

This starts one node and its private PostgreSQL database and prints the node's address,
normally http://localhost:8080. If port 8080 is already in use, the script tries 8081, then
8082, and so on until it finds a free port, and starts the node there. Running it again while
the node is up keeps the port it already has. (`NODE_PORT=9000 ./start.sh` starts the search
at another port.)

`start.sh` is a thin wrapper around `docker compose up --build -d`; you can run that directly
if you prefer, in which case the port is fixed at `NODE_PORT` (default 8080) and the start
fails if it is taken.

- **First visit:** the sign-up page is shown. Create the node's account (one account per node).
- **Every later visit:** the login page is shown; sign in with that username and password.

The account and all other data live in the `db-data` volume, so they survive
`docker compose down` and restarts. `docker compose down -v` deletes them and brings the
sign-up page back.

| Command                      | Effect                                        |
|------------------------------|-----------------------------------------------|
| `docker compose logs -f node`| Follow the node's log                         |
| `docker compose down`        | Stop the node, keep its data                  |
| `docker compose down -v`     | Stop the node and delete its account and data |

### Joining other nodes

A node on its own has nobody to talk to: every participant runs their own node. A node is
online only while its owner is signed in. A node nobody has signed in to is not shown to the
other participants at all, and one whose owner signs out shows as offline (within one gossip
interval, 10 s). Peers are listed under their owner's username.

**Several nodes on one machine** find each other automatically. Copy the project folder (each
copy is a separate node with its own database) and run `./start.sh` in each copy: the first
takes port 8080, the next 8081, and so on. Open each address, sign up and sign in. Within a
few seconds of both owners being signed in, each node lists the other; click it and start
chatting. This works because a node, unless told otherwise, looks for other nodes on this
machine on ports 8080-8089.

**Nodes on different machines** need two settings each: `P2P_ADVERTISE_URL`, an address the
other nodes can reach, and `P2P_SEEDS`, the advertised URL of any one existing node:

```
P2P_ADVERTISE_URL=http://192.168.1.11:8080 P2P_SEEDS=http://192.168.1.10:8080 ./start.sh
```

**Legacy `docker-compose` 1.x** (the old Python tool, written with a hyphen) has two bugs on
current Docker Engine versions that are unrelated to this project: it crashes with
`KeyError: 'ContainerConfig'` when it has to recreate a container after a rebuild (run
`docker-compose down` first), and its log viewer can crash with a traceback ending in
`watch_events` unless you start with `-d`. Use Compose v2 (`docker compose`) instead.

## Running a single node

A node needs three pieces of configuration, all environment variables:

| Variable            | Meaning                                                                     | Default                                      |
|---------------------|-----------------------------------------------------------------------------|----------------------------------------------|
| `P2P_NODE_NAME`     | Label other participants see. Informational only, not an identity.          | the account's username                       |
| `P2P_ADVERTISE_URL` | URL at which **other nodes** can reach this node.                           | `http://localhost:<port>`                    |
| `P2P_SEEDS`         | Comma-separated URLs of any existing nodes.                                 | *(empty)*; with Docker: this machine, ports 8080-8089 |
| `SERVER_PORT`       | HTTP port.                                                                  | `8080`                                       |
| `DB_URL`            | JDBC URL of this node's own database.                                       | `jdbc:postgresql://localhost:5432/p2pchat`   |
| `DB_USERNAME`       | Database user.                                                              | `p2pchat`                                    |
| `DB_PASSWORD`       | Database password.                                                          | `p2pchat`                                    |

Protocol tuning (gossip interval, retry backoff, message expiry, session lifetime, …) lives
under `p2p.*` in [application.yml](src/main/resources/application.yml); any of it can be
overridden with environment variables such as `P2P_RETRY_MAX_BACKOFF=10m`.

### Option A: Docker (node + database)

```
cp .env.example .env        # optional: name, port, advertise URL, seeds, DB password
docker compose up --build -d
```

The node listens on `NODE_PORT` (default 8080). Its database is in the `db-data` volume and
is not exposed outside the Compose network. Without `P2P_ADVERTISE_URL` the node advertises
`http://host.docker.internal:<NODE_PORT>`, which only other Docker nodes on the same machine
can reach; set it to your host name or IP when other machines take part.

### Option B: from source

Requires JDK 17 or newer and a PostgreSQL database for this node. Maven is downloaded by the
included wrapper.

1. Create the node's database:

   ```
   docker run -d --name p2pchat-db -p 5432:5432 -e POSTGRES_DB=p2pchat -e POSTGRES_USER=p2pchat -e POSTGRES_PASSWORD=p2pchat postgres:16-alpine
   ```

2. Build:

   ```
   ./mvnw clean package
   ```

   (Windows: `.\mvnw.cmd clean package`.) This also runs the test suite; add `-DskipTests`
   to skip it.

3. Run. First node of a network:

   ```
   P2P_NODE_NAME=alice P2P_ADVERTISE_URL=http://192.168.1.10:8080 java -jar target/p2p-chat.jar
   ```

   Any later node, pointing at one or more existing members:

   ```
   P2P_NODE_NAME=bob P2P_ADVERTISE_URL=http://192.168.1.11:8080 P2P_SEEDS=http://192.168.1.10:8080 java -jar target/p2p-chat.jar
   ```

   PowerShell sets variables first: `$env:P2P_NODE_NAME = 'alice'`, and so on, then
   `java -jar target/p2p-chat.jar`.

4. Open `http://localhost:8080`, create the node's account, sign in.

The schema is created automatically by Flyway on first start. The node's signing key is
generated on first start and stored in its database, so **the database is the node's
identity**: keep it to keep your node id, and treat backups of it as secret.

## Tests

```
./mvnw test
```

No Docker or PostgreSQL is needed: each test node gets a private in-memory H2 database.
The suite starts real, independent nodes that communicate over HTTP on separate ports.

| Suite | Covers |
|-------|--------|
| [AuthenticationTest](src/test/java/io/p2pchat/AuthenticationTest.java) | Anonymous and bad-token requests are rejected; login grants access; logout revokes the session; a new login replaces the previous session; one account per node; passwords stored as BCrypt hashes and never returned. |
| [NetworkTest](src/test/java/io/p2pchat/NetworkTest.java) (3 nodes) | Discovery through gossip from a single seed; a node stays invisible until its owner signs in; messaging between every pair; node leaving and rejoining; forged-sender, tampered and replayed messages rejected; forged routing record rejected; offline peer → queue → retry → recovery after restart with exactly-once storage; signed-out node shows as offline, refuses delivery and receives after sign-in. |

## HTTP API

All `/api/**` calls except `status`, `register` and `login` need `Authorization: Bearer <token>`.

| Method & path                      | Purpose                                                        |
|------------------------------------|----------------------------------------------------------------|
| `GET  /api/auth/status`            | `{"registered": bool}`: whether the node's account exists yet. |
| `POST /api/auth/register`          | `{username, password}`: create the node's single account.      |
| `POST /api/auth/login`             | `{username, password}` → `{token, expiresAt}`.                 |
| `POST /api/auth/logout`            | Invalidate the current session.                                |
| `GET  /api/node`                   | This node's id, name and advertised address.                   |
| `GET  /api/peers`                  | Known peers with reachability status.                          |
| `POST /api/peers`                  | `{address}`: contact an existing node now (manual join).       |
| `POST /api/messages`               | `{recipientId, body}` → `202` and the queued message.          |
| `GET  /api/messages?peerId=&limit=`| Conversation history with one peer, oldest first.              |

Example:

```
TOKEN=$(curl -s localhost:8080/api/auth/login -H 'Content-Type: application/json' -d '{"username":"<username>","password":"..."}' | jq -r .token)
curl -s localhost:8080/api/peers -H "Authorization: Bearer $TOKEN"
curl -s localhost:8080/api/messages -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{"recipientId":"<peer node id>","body":"hello"}'
```

`/p2p/gossip` and `/p2p/messages` are the node-to-node protocol; see
[ARCHITECTURE.md](ARCHITECTURE.md).

## Deployment notes

- Nodes must be able to reach each other at their advertised URLs. Nodes behind NAT need a
  port forward, a VPN/overlay network, or a reverse proxy.
- Message authenticity and integrity are end-to-end (signatures), but transport is plain HTTP
  unless you put each node behind a TLS-terminating reverse proxy and advertise an `https://`
  URL. Do that on untrusted networks: without it, message text and session tokens are readable
  on the wire.
- Scope: 1-to-1 text messages only. No groups, attachments, reactions or read receipts.
