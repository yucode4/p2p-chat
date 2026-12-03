# Architecture notes

## Shape of the system

```
          alice's machine                               bob's machine
┌────────────────────────────────┐            ┌────────────────────────────────┐
│ browser ──/api (Bearer token)─►│            │◄─/api (Bearer token)── browser │
│          ┌──────────────────┐  │  /p2p/*    │  ┌──────────────────┐          │
│          │  node (Spring)   │◄─┼────────────┼─►│  node (Spring)   │          │
│          └────────┬─────────┘  │ signed JSON│  └────────┬─────────┘          │
│          ┌────────▼─────────┐  │ over HTTP  │  ┌────────▼─────────┐          │
│          │ PostgreSQL (own) │  │            │  │ PostgreSQL (own) │          │
│          └──────────────────┘  │            │  └──────────────────┘          │
└────────────────────────────────┘            └────────────────────────────────┘
```

One node = one participant = one process + one private database. Nodes are symmetric; none
has a special role. Each node exposes two HTTP surfaces with different trust models:

| Surface    | Caller              | Authenticated by                                   |
|------------|---------------------|----------------------------------------------------|
| `/api/**`  | the node's own user | session token (after password login)               |
| `/p2p/**`  | other nodes         | Ed25519 signature on every payload, checked in the handler |

Code layout (`io.p2pchat`):

| Package    | Responsibility |
|------------|----------------|
| `crypto`   | Ed25519 sign/verify, node-id fingerprint, canonical encoding of signed data |
| `identity` | The node's key pair; the only code that signs |
| `protocol` | Wire records (`PeerDescriptor`, `GossipMessage`, `MessageEnvelope`, `DeliveryReceipt`) and their verification rules |
| `auth`     | Local account, sessions, bearer-token filter |
| `peer`     | Routing table, gossip, outbound HTTP client |
| `message`  | Message store, outbox delivery and retry, inbound verification |
| `config`   | Settings, security filter chain, shared infrastructure beans |

## Identity verification

**A node id is the hash of a public key.** On first start a node generates an Ed25519 key
pair. Its id is the first 160 bits of `SHA-256(public key)`, hex-encoded. Ids are therefore
self-certifying: proving you are node `3fa9…` means producing a signature that verifies
under a key that hashes to `3fa9…`. No certificate authority or identity registry is needed,
which is what keeps the design free of central components.

**Every message is signed.** A `MessageEnvelope` carries
`messageId, senderId, senderPublicKey, recipientId, sentAt, body, signature`. The signature
covers a canonical, length-prefixed encoding of everything except the key and signature
themselves, prefixed with a domain tag (`p2pchat/message/v1`). The receiver accepts the
envelope only if all hold:

1. `recipientId` is its own id (so a message captured in transit cannot be replayed to a third node);
2. `fingerprint(senderPublicKey) == senderId` (the key really belongs to the claimed sender);
3. the signature verifies under that key (the content is exactly what the sender wrote).

The plaintext `senderId` field is never trusted on its own. An attacker who claims Alice's id
fails check 2 if they attach their own key, and check 3 if they attach Alice's. Changing any
signed field breaks check 3. Display names are labels only and play no part in identity.

**Receipts are signed too.** The recipient answers with a `DeliveryReceipt` signed over
`(messageId, senderId, recipientId)`. The sender marks a message `DELIVERED` only after
verifying the receipt against the recipient's known key. Something else answering `200 OK`
at the recipient's address cannot make a message silently vanish; the sender keeps retrying.

**Local users.** A node has one account, created on first run. The password is stored as a
BCrypt hash (cost 12). Login issues a random 256-bit bearer token, of which only the SHA-256
hash is stored. Logout deletes that row, so the token is dead immediately. A node has one
owner and therefore one session: logging in again replaces the previous session, and a
restarted node starts with no session at all, so a token left behind in a closed browser tab
cannot keep the node online across either event. Login failures return one
generic error and take the same time whether or not the username exists.

A node is online **only while its user is signed in**: with no active session it answers
inbound deliveries and gossip with `503` (senders keep their messages queued), and its own
outbox and gossip stay idle. Its routing record stays in the tables of peers that already
know it, marked `OFFLINE`, so it is reachable again the moment its owner signs in.

## Peer discovery and membership

**Routing record.** Each node describes itself with a `PeerDescriptor`:
`nodeId, publicKey, address, displayName, issuedAt, signature`, signed with its own key.
Because only the owner can produce one, descriptors can be relayed by anyone without being
alterable, and no node can re-point another node's address at itself. A node's routing table
(`peers` table) holds the newest valid descriptor it has seen for each other node; a
descriptor replaces a stored one only if its `issuedAt` is higher, so stale records cannot be
replayed over fresh ones.

**Joining.** A new node needs the URL of any one existing member (`P2P_SEEDS`, or "Add" in the
UI). On start it sends that member a gossip message. Seeds are ordinary nodes used as first
contacts, not coordinators: any member works, and once a node knows live peers it no longer
uses its seeds unless it becomes isolated again. The Docker setup's default seed list is
simply "this machine, ports 8080-8089", which is how several local nodes meet with no
configuration; addresses where nothing answers are skipped.

**Presence follows sign-in.** A node takes part only while its owner is signed in. Without
a session it sends no gossip and answers `/p2p/gossip` with `503`. Nodes that have never met
it therefore do not list it at all; nodes that already know it mark it `OFFLINE` on their next
exchange (within one gossip interval when the network is small) and keep it in their table.
Signing in triggers an immediate gossip round to every known peer and seed, so the node shows
up as `ONLINE` within seconds and messages queued for it are flushed at once.

**Gossip (push-pull anti-entropy).** Every `gossip-interval` (10 s) a node picks
`gossip-fanout` (3) random peers and POSTs `/p2p/gossip` with its own descriptor plus every
descriptor it knows. The peer merges them and replies with its own view, which the caller
merges in turn. Each descriptor is verified individually on merge, whoever relayed it.
Knowledge of a new node reaches all 50 members in a handful of rounds; at this size sending
full lists is a few kilobytes and needs no digests or deltas.

**Failure detection.** Reachability (`ONLINE` / `OFFLINE`) is each node's private opinion,
derived from its own gossip exchanges, and is never gossiped. A failed exchange marks the
peer `OFFLINE`; any successful exchange in either direction marks it `ONLINE`. Offline peers
stay in the table and remain gossip targets, so recovery is noticed.

**Leaving and recovery.** A node that stops is simply seen as `OFFLINE`; nothing else changes
and nobody needs to restart. When it comes back it has the same identity (key pair in its
database) and still remembers its peers. It starts signed out; as soon as its owner signs in,
its first act is to gossip with **all** of them.
Each one sees it return, marks it `ONLINE`, and flushes any messages queued for it. If its
address changed, the freshly issued descriptor replaces the old one everywhere.

**Bounded membership.** A node accepts at most `max-members - 1` (49) peers. Live nodes
re-issue their descriptor hourly; descriptors older than `peer-expiry` (7 days) are rejected
and pruned, so departed members eventually free their slots without tombstones.

## Delivery and retry

```
POST /api/messages ─► INSERT (PENDING) ─► 202 Accepted          user is never blocked
                           │
                 background worker, one per peer
                           │
              POST peer/p2p/messages (signed envelope)
              ┌────────────┼──────────────────────────┐
     valid signed receipt  │ unreachable/timeout/5xx  │ 400/403/409/413/422
              ▼            ▼ 503 (signed out), 404    ▼
          DELIVERED    stay PENDING, back off       FAILED
```

- **Outbox.** Sending writes the signed message to the local `messages` table as `PENDING`
  and returns `202` at once. Delivery runs on a background pool, so a dead peer never blocks
  the user, and queued messages survive a restart of the sender.
- **Ordering.** Messages to one peer are sent oldest-first by a single worker at a time.
- **Retry.** A retryable failure backs off the whole queue for that peer exponentially:
  2 s, 4 s, 8 s … capped at `retry-max-backoff` (5 min). A poller picks up due queues every
  2 s. Backoff is cut short when the peer is heard from again (gossip in either direction, or
  a message from it).
- **Giving up.** Messages older than `message-max-age` (24 h) become `FAILED`. Rejections that
  retrying cannot fix (bad signature, oversize, id conflict) fail immediately.
- **No duplicates.** Delivery is at-least-once on the wire: if a receipt is lost, the sender
  retries. The sender-generated message id is the primary key of the recipient's `messages`
  table, so a redelivery cannot be stored twice. The recipient recognises it, stores nothing
  and re-acknowledges with `duplicate: true`. A different message reusing an existing id gets
  `409`. The result is exactly-once storage and display.

## Persistence

Each node owns one relational database (PostgreSQL in deployment, H2 in tests), with schema
managed by Flyway ([V1__init.sql](src/main/resources/db/migration/V1__init.sql)):

| Table           | Contents |
|-----------------|----------|
| `node_identity` | The node's key pair (single row) |
| `users`         | Local account with BCrypt password hash |
| `sessions`      | SHA-256 hashes of active session tokens, with expiry |
| `peers`         | Routing table: verified descriptors plus local reachability status |
| `messages`      | Conversation history in both directions; outbound rows are also the outbox |

Nothing is shared between nodes. Each side of a conversation keeps its own copy.

## Security posture and known limits

Covered: hashed credentials; authenticated user API; cryptographic sender, content and
recipient binding; unforgeable routing records; replay-safe delivery; error responses without
stack traces or internals; logs that contain ids and outcomes but never message bodies,
tokens, passwords or keys. Peer addresses are restricted to plain `http(s)://host[:port]`
origins and redirects are never followed.

Deliberately out of scope, in rough order of what to add next:

- **Confidentiality.** Messages are signed, not encrypted. Use TLS between nodes (reverse
  proxy + `https://` advertise URL). End-to-end encryption would add an X25519 key to the
  descriptor and encrypt bodies per recipient.
- **Open membership.** Anyone who can reach a node can join the network and message its
  members; identities cannot be forged, but there is no invitation or allow-list step.
- **Key at rest.** The node's private key is stored unencrypted in its own database.
- **Login throttling.** There is no lockout or rate limit on password attempts or on `/p2p`
  endpoints beyond BCrypt's cost; rate-limit at the reverse proxy if exposed to the internet.
- **Direct reachability.** Nodes deliver directly and do not relay for each other, so two
  nodes that cannot reach each other cannot chat even if both reach a third.
- **Sign-out propagation.** There is no "goodbye" message: peers notice a sign-out on their
  next gossip exchange with that node, which in a large network can take a few rounds.
