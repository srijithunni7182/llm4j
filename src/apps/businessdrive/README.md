# BusinessDrive

**The "getting clients" lane, run on a schedule, under governance.** BusinessDrive reads what a product's own
sources say about it (a GitHub repository, its website, a Facebook page, an Instagram account) and keeps
announcing its features on the company's channels: LinkedIn, X, a Facebook page and a blog. It emails a
newsletter to contacts who opted in, writes one-to-one first emails to prospects it finds, and tracks every
link it publishes, so each click and each lead is traced back to the channel and the feature that brought it.
It runs on a monthly credit allowance and emails the owner when the allowance runs low.

It is built for a company, not a single creator. There are workspaces per brand, people with roles, policies that
compliance owns, an audit log of every send, a switch that stops every send at once, and consent records with a
working unsubscribe.

> **Models write; code and people decide what goes out.** A model never chooses who is emailed, never decides
> whether a channel may post without asking, never sees a contact list and cannot skip an approval. The rules are
> Java tasks and policy files, and Loom refuses at run time to let model-written text out until it has passed
> every policy.

Not published; built with `-Pextended`. It is an application on llm4j, kept in this repository so it is tested
against the current libraries.

## Try it with no key

```bash
make setup                         # once, at the root of the checkout
cd src/apps/businessdrive
./run.sh --offline                 # http://127.0.0.1:8790
```

Offline, the models are stand-ins (`OfflineModels`) and the channels only record what they would have sent.
The demo workspace is Ledgerline, a fictional invoicing product whose website is served from memory. On start,
BusinessDrive prints a one-time token for the demo admin, adds three demo contacts (two confirmed) and starts one
campaign, so there are drafts waiting. Open the console at `http://127.0.0.1:8790/` and sign in with that token.

## The console

The console is the v3 design: a field of nine live tiles, with the brand and the send state in a spine on the
right. Each tile shows one number; hovering or focusing it slides its detail in, and Enter on a pinned tile
opens its full view. It is plain HTML, CSS and JavaScript served by BusinessDrive itself (`src/main/resources/console`),
with the design's tokens (`tokens.css`) as they were handed off, and no build step or dependency.

| Tile | Shows | From |
|---|---|---|
| Value | leads this month, cost per lead, the chain from features to leads, leads by channel | the link book and the credit ledger |
| Decide | each draft waiting for a person, on "paper", exactly as it will go out, with the evidence it rests on, the policy result and the channel's trust | the draft book (`PresentDraft`) |
| Agents | the five agents (scout, writer, checker, publisher, prospector): what each is doing now and has spent; trust per channel; recent sends with receipts; **Stop all sends** | the host's trace, the credit ledger, the audit log |
| Trace | each lead's trail, link ← feature ← source, and every feature with its evidence | the link book and the catalog |
| Pipeline | leads, clicks and runs; start a run now | the host |
| People | opted-in, unconfirmed and suppressed contacts; prospects written to | the contact book and the send log |
| Trust | each channel's ladder | the trust ledger |
| Ledger | every send, decline and refusal, with the exact text | the audit log |
| System | fuel, channels, sources, people and roles (read-only: they live in the workspace file) | the workspace |

The console never invents a number. Deals, meetings and pipeline need a CRM, so it says none is connected. An
expected value per draft needs history, so it says "no estimate yet". Offline models have no price, so spend reads
"unpriced". The sign-in token is kept in the browser tab's session only. The pages are served under a strict
Content-Security-Policy (scripts only from BusinessDrive itself; fonts from Google Fonts, which you can self-host
instead).

**Stopping sends.** An admin's **Stop all sends** takes effect at once and is logged. Runs keep reading, writing
and checking. While stopped, nothing can be approved (a decline still works), so whatever waited still waits.
**Resume sends** asks for a reason, which goes into the ledger; waiting items still need their approvals.

## What a run does

```mermaid
flowchart LR
    C[CreditCheck] -->|exhausted| N1[NotifyOwner<br/>campaigns paused] --> X1([PAUSED_NO_CREDITS])
    C --> R[ReadSources<br/>GitHub, site, Facebook, Instagram] --> E[[extract ProductFacts]]
    E --> P[PickFeature<br/>evidence must be in the cited source] -->|nothing new| X2([NOTHING_NEW])
    P --> PL[PlanPosts<br/>one per connected channel,<br/>each with its own tracked link]
    PL --> W[Copywriter] --> K{{check against<br/>Brand, Claims, Conduct}}
    K -- violated --> ED[Editor rewrites] --> K
    K -- passed --> T[ChannelTrust]
    T -- acts --> PUB[Publish]
    T -- asks --> A([a brand approver says yes]) --> PUB
    A -- no --> D[RecordDecline<br/>channel asks again from zero]
    PUB --> SA[SelectAudience<br/>confirmed, not suppressed,<br/>at most weekly] --> NL[Copywriter: newsletter] --> K2{{check}} --> A2([compliance says yes]) --> SC[SendCampaign]
```

Boxes in plain text are Java tasks (`src/main/java/.../tasks`), and no model can call them. The workflow is
[`businessdrive.loom`](businessdrive.loom). There are three workflows on schedules: `Campaign` (Tuesdays and Thursdays),
`Prospects` (Wednesdays) and `WeeklyReport` (Mondays). The times are UTC; change them in the script.

| What | Where the rule lives | The rule |
|---|---|---|
| Only stated features are announced | `PickFeature` | A feature is kept only when its evidence (at least 4 words) appears in the text of the source it cites. A feature a model inferred never reaches a writer. |
| Every post is checked before it can leave | `check … against Brand, Claims, Conduct`; `policies/*.md` | An evaluator judges each rule. *Unsure* blocks like *violated*. A violation is rewritten once and checked again; if it still fails, it is not published. Loom refuses to pass unchecked model text to a task that sends. |
| A channel earns the right to post on its own | `TrustLedger`, `ChannelTrust` | It asks a person until 10 approvals in a row; after that it posts on its own, if the workspace's ceiling for it is `acts`. One post in 10 is still put to a person (a spot check). One decline sends it back to asking, from zero. |
| Posts are what they claim to be | `Publish` | The text must fit the channel's limit and carry its tracked link. A frozen workspace sends nothing. A step never sends twice, and an unknown outcome is reported, never retried. |
| Newsletters go only to people who opted in | `ContactBook`, `SelectAudience`, `SendCampaign` | Confirmed (double opt-in) and not suppressed, read again at the moment of sending. Every message carries the sender's postal address, why the reader gets it, and a one-click unsubscribe (RFC 8058). At most one newsletter a week. Always approved by compliance. |
| Prospects are written to once, by a person's choice | `ProspectCheck`, `SendOutreach` | The address must be a business address on the domain of the page it was found on (not free mail), not suppressed, not already a contact and never written to before. At most 10 a week. The organisation's name must be a plain name. Each email is approved by compliance. |
| Spending stays inside the allowance | `CreditLedger`, `CreditCheck` | A run starts only when what is left covers one run's reserve. Each run is charged once for every model call, across pauses and month ends. The owner is warned at the alert share and told when campaigns pause. |

## Running it for real

1. **Workspaces.** Copy `workspaces.example/acme.json` to `workspaces/<id>.json`, one file per brand or product
   (the file's name is its id). Every setting is checked when BusinessDrive starts, and a file with an unknown
   setting is refused. `workspaces/` is git-ignored.
2. **Tokens.** `./run.sh token` prints a new API token and its SHA-256. Give the token to the person once, and
   put the hash in their `tokenSha256`. Do the same for `leadTokenSha256`, the token your sign-up form or CRM
   sends with each lead. BusinessDrive stores only the hashes.
3. **Secrets.** Create the encrypted secret store with `weave secrets` (`.loom/secrets.store`, its key in
   `.loom/secrets.key`). Bind each secret to the one host that may receive it:

   | Secret (as named in the workspace) | Host it is bound to | What it is |
   |---|---|---|
   | `ANTHROPIC_API_KEY` (or your provider's) | the provider's API host | the models |
   | `businessdrive-signing-key` | none (used locally) | 32 random bytes, base64: signs unsubscribe links |
   | channel `secret` for `linkedin` | `api.linkedin.com` | a member token with `w_organization_social`, from an admin of the page |
   | channel `secret` for `x` | `api.x.com` | an OAuth 2.0 user token with `tweet.write` |
   | channel `secret` for `facebook`, source `secret` | `graph.facebook.com` | a page token with `pages_manage_posts` (and `pages_read_engagement`, `instagram_basic` to read) |
   | channel `secret` for `blog` | `dev.to` | a DEV API key |
   | `mailSecret` | `api.sendgrid.com` | a SendGrid API key with Mail Send |
   | source `secret` for `github` (optional) | `api.github.com` | only for a private repository |

   Secret names are a letter, then letters, digits, `_` or `-`. Never put a key in a workspace file, in the
   script or on the command line.
4. **Prices.** The allowance is in money, so live mode refuses to start without `prices.properties` beside the
   script, in the form `claude-sonnet-5-5 = <input> / <output>` (per million tokens). Copy the figures from your
   provider's price page. BusinessDrive ships none, because prices change.
5. **Serve.** `./run.sh` serves on `127.0.0.1:8790`. Put it behind a TLS-terminating reverse proxy at your
   `publicBaseUrl`. Only `/go/`, `/u/` and `/leads/` need to be reachable from the internet; keep `/api/` on your
   network.

The LinkedIn adapter sends `LinkedIn-Version: 202510`. LinkedIn serves each version for about a year, so move
`LinkedInChannel.API_VERSION` forward then.

## The API

Every `/api` request carries `Authorization: Bearer <token>`. What a person may do follows their roles in that
workspace.

| Method and path | Who | What |
|---|---|---|
| `GET /api/workspaces` | anyone with a token | the workspaces you work on, with your roles |
| `GET /api/workspaces/{id}/state` | the workspace's people | everything the console shows, in one document, including each waiting draft's exact text and whether you may answer it |
| `GET /api/workspaces/{id}/overview` | the workspace's people | leads this week and month, cost per lead, each channel's level, streak and results, credits, incidents |
| `GET /api/workspaces/{id}/approvals` | the workspace's people | what runs are waiting on: kind (`post`, `newsletter`, `outreach`), the role that may answer, and the exact question with the exact text |
| `POST /api/workspaces/{id}/approvals` `{runId, stepId, decision: approve\|decline}` | `brand_approver` for posts; `compliance` for email | answers one |
| `GET /api/workspaces/{id}/runs` | the workspace's people | runs, newest first |
| `POST /api/workspaces/{id}/runs` `{workflow: Campaign\|Prospects\|WeeklyReport}` | `marketer` or `admin` | starts one now |
| `GET /api/workspaces/{id}/features` | the workspace's people | the feature catalog, with evidence, sources and announcements |
| `GET /api/workspaces/{id}/audit` | the workspace's people | the last 500 entries: every send, decline, refusal and freeze, with the exact text, who decided and the policies' fingerprint |
| `POST /api/workspaces/{id}/freeze` `{on: true}` or `{on: false, reason}` | `admin` | stops every send; resuming needs a reason, logged in the ledger |
| `GET`/`POST /api/workspaces/{id}/contacts`, `POST …/contacts/erase` `{email}` | `compliance` or `admin` | export, add one contact (with `consentSource`, `consentAt`, `confirmed`), erase one (GDPR): the address is then suppressed for good |
| `GET /go/{code}` | public | counts a click and redirects to the product with `utm_source=businessdrive`, `utm_medium=<channel>`, `utm_campaign=<feature>`, `utm_content=<code>` |
| `GET`/`POST /u/{workspace}/{token}` | public (signed token) | the unsubscribe page, and the one-click unsubscribe |
| `POST /leads/{workspace}` `{email?, code?, source?}` | the workspace's lead token | records a lead, attributed through `code` (the `utm_content` your form kept) |

## Tests

```bash
mvn test        # 103 tests: the rules, the adapters, the server, a whole campaign on the real Loom host, and the script's own checks
```

- `WorkflowScriptTest` runs `weave check` (the golden-case gate and the policy exits), the 22 trajectory cases in
  `tests/` and a mock `weave eval`.
- `EndToEndTest` runs real campaigns on a durable `LoomHost` with stand-in models. It covers approvals by role, a
  decline, the freeze, a newsletter, the weekly report, and spend charged once across a pause.
- Every guard was checked by breaking it on purpose: the freeze, the evidence check, the consent filter and the
  free-mail rule each turn tests red.

The golden cases in `eval/golden/` (the extractors, and a breaking and a clean case for each policy rule) were
drafted by an assistant. Your compliance reviewer should read and correct them before real use.

## What is not built yet

- **Edit before approving.** An approval is yes or no; to change a draft, decline it and the next run writes
  another (a Loom gap: see [FRAMEWORK_GAPS.md](FRAMEWORK_GAPS.md), A4).
- **Drafts the checker held back.** A draft that still breaks a rule after its rewrite is dropped and noted in the
  run; the console doesn't list it yet.
- **Expected value per draft.** Shown as "no estimate yet" until there is a defined method and enough history.
- **Per-workspace schedules.** The script's schedules run the workspace `default`. For more workspaces, add a
  `schedule` block for each, or start runs through the API from your own scheduler.
- **Instagram publishing.** A post there needs an image. Instagram is read as a source only.
- **CRM sync.** Leads arrive by webhook and stay in BusinessDrive; pushing them to HubSpot or Salesforce comes next.
- **Rate limits on the public endpoints.** Put them in the reverse proxy.
- **Single sign-on.** People sign in with API tokens.

The design, its bounds and its failure decisions are in [HARNESS.md](HARNESS.md). What llm4j and Loom did not do
for us while building it, and how we worked around each, is in [FRAMEWORK_GAPS.md](FRAMEWORK_GAPS.md).
