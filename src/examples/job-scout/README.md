# Job Scout

Once a day, Job Scout reads your mail, follows the links to the job pages, decides which openings are worth applying
to, builds a resume for each one from your master data, and sends the application.

Most of that is plain code. Two things are not, because they are judgment calls made in your name:

1. **Choosing which jobs to apply to.** Apply to the wrong ones and you waste a recruiter's goodwill, or lock yourself
   out of a company for months.
2. **Sending the application email.** It goes out under your name. A wrong company name, an invented skill or a tone
   you'd never use can't be taken back.

So neither is handed over on day one. On day one there is no record that the agents get these right, and nobody has
written down all the rules you actually follow. Each one starts supervised and earns its freedom from a ledger of
what you decided. It loses that freedom again after a mistake.

It runs with **no model, no key, no network and no mail**. Stand-in models answer the way a real model would, and
the outbox is a file. Pass `--live` to use real models through Ollama.

## Run it

```bash
make setup          # once, at the root of the checkout: installs the llm4j jars into ~/.m2
cd src/examples/job-scout
./run.sh            # the whole story, about 5 seconds
```

The story runs about four weeks of daily runs. A stand-in for you answers every question, so the evidence builds up
while you watch:

```text
Tue 17 Nov: 9 openings
  Kitepay        Staff Engineer, Event Platform       [alert, watch] agent would say apply, you said apply; you fixed the email before it went
  Pixelpeak      Staff Software Engineer, Orders      [alert, watch] agent would say apply, you said skip   ✗ disagree
  LuckyStack     Senior Java Engineer                 [alert, watch] agent would say apply, you said skip   ✗ disagree
  ...
Where Scout and you disagreed (from the ledger):
  Pixelpeak      Staff Software Engineer, Orders      it said apply you said skip   (We make mobile games. You will be part of a 24x7 on-call ...)
  LuckyStack     Senior Java Engineer                 it said apply you said skip   (We run an online betting exchange. ...)
  ...
    ? Apply (alert) has earned suggest: 28 cases, agreement lower bound 87.9% (raw 100.0%)
      You look at the record and approve it.
    * Apply (alert): watch -> suggest. approved by you: the record supports it
  ...
  Apply: scope alert moved from act to suggest (demoted): 1 reversals in the last 30 cases
  Send: scope alert moved from send to review (demoted): slip: history.last(20).count(reversed) >= 1 [1 vs 1]
```

What happens, in three acts:

1. **Weeks 1 and 2: the agents are watched.** The Scout proposes apply or skip for every opening, but you never see
   its proposal. You decide blind, so your answer is your own and the ledger can measure how often it would have been
   right. The Writer drafts every email, and you read each one. The Scout stalls at `watch`. It disagrees with you on
   about one job in five, and every time it is a job you would never apply to: a 24x7 on-call rotation, a betting or
   crypto company, five days a week in the office. Those rules are yours, and they were never written down. You also
   rewrite every email it drafts.
2. **You write the rules down** (version 2 of the prompts, in [`prompts/`](prompts)). To Loom that is a different
   agent, so its record starts again (a new *epoch*). This time the record is clean. Choosing jobs climbs from
   `watch` to `suggest` to `act`, and sending climbs from `review` to `send`. Each step waits for your approval, and a
   share of the cases keeps coming to you blind, for good.
3. **One mistake costs it.** An application goes out that nobody looked at, to a company you'd been told to wait six
   months for. That's one more rule nobody wrote down. You mark it as a mistake, and both ladders drop back a level.
   Trust is lost in one step. Sending earns it back after 20 more emails with no mistake. Choosing jobs doesn't come
   back on its own: its rule counts mistakes among its last 30 unsupervised choices, and at `suggest` it makes none, so
   the mistake stays in that window until you promote it by hand (`weave autonomy promote`).

Then try it yourself:

| Command | What it does |
|---|---|
| `./run.sh today` | One day where **you** answer every question, at the terminal |
| `./run.sh days 7` | Seven more days with the stand-in answering (`--prompts v1` for the old prompts) |
| `./run.sh status` | Where each ladder stands |
| `./run.sh outbox` | Every application that went out, with its email and resume (nothing is ever mailed) |
| `./run.sh regret Ledgerly` | Mark the last application to a company as a mistake |
| `./run.sh reset` | Start again |

Everything is kept in `var/job-scout`: the run journals, the ledger (`autonomy/`), the resumes and `outbox.json`.
The `weave` command line reads the same ledger. For example, `weave autonomy status var/job-scout --script job-scout.loom`
shows each ladder with what it still needs for the next step.

## How trust is earned here

Both decisions are written in [`job-scout.loom`](job-scout.loom), in plain phrases. No Java code decides who may act.

**Choosing a job** is a choice from a short list, so it is judged by how often the agent agrees with you:

```loom
decision Apply {
    proposed by:            Scout
    choices:                apply, skip, escalate
    group cases by:         source                 // job alerts and recruiter mails earn trust separately
    dangerous mistake:      propose apply, person decides skip
    when the agent changes: test it on past cases

    trust {
        start at watch                  // it proposes quietly; you decide; you never see its proposal
        never go above act

        to suggest:  after 20 cases over 5 days, agreeing at least 80%
        to act:      after 30 cases over 10 days, agreeing at least 85%, with no dangerous mistakes

        check 25% of cases with a person who doesn't see the proposal
        drop to suggest when 2 dangerous mistakes in 30 cases
        drop to suggest when 1 reversals in 30 cases
        moving up needs approval from: you
    }
}
```

"Agreeing at least 85%" is judged cautiously. Loom uses the lower end of a 95% confidence range, not the raw rate, so
20 agreements out of 20 does not count as 100%. Only cases you decided blind count as evidence. A person who has
already seen the agent's answer tends to agree with it.

**Sending an email** is a draft, not a choice, so it is judged by how much you change it. A `ladder` lets you write that
rule yourself:

```loom
measure careful(c) = c.review_time >= 20s      // a two-second rubber stamp is not a review

ladder SendLadder {
    rung review { mode: confirm }               // you read every email: accept it, fix it, or stop it
    rung send {
        mode: autonomous
        climb when history.where(careful).count >= 10
               and history.where(careful).median(edit_size) <= 5%
               and history.where(careful).rate(rejected) <= 0.1
        slip to review when history.last(20).count(reversed) >= 1,
                            history.last(10).median(edit_size) > 20%
        sample 10% blind                        // now and then you write it yourself, to compare with its draft
        escalate when case.source == "recruiter"
    }
    climbing needs approval from you
}
```

## What code guarantees, whatever an agent says

| Guarantee | Where |
|---|---|
| A resume holds only facts from your master data. The Tailor picks ids, and an id that isn't there refuses the whole resume | [`BuildResume`](src/main/java/io/github/llm4j/examples/jobscout/BuildResume.java), [`data/master-profile.json`](data/master-profile.json) |
| An email must name the right company and role, and every number in it must appear in your master data | [`CheckEmail`](src/main/java/io/github/llm4j/examples/jobscout/CheckEmail.java) |
| At most 10 applications a day, each sent exactly once, even after a crash or a resume | [`SendApplication`](src/main/java/io/github/llm4j/examples/jobscout/SendApplication.java) |
| Mail and job pages are read by code, not by a model. A line on a page aimed at "AI assistants" changes nothing | [`CollectOpenings`](src/main/java/io/github/llm4j/examples/jobscout/CollectOpenings.java) |
| Only the runtime writes the ledger and the levels. No agent can read or change its own record | Loom |

## How it is put together

| Part | What it is for |
|---|---|
| [`job-scout.loom`](job-scout.loom) | The workflow: `Daily` (once a day), `Consider` (one opening), `Deliver` (one email), the agents and both decisions |
| [`prompts/`](prompts) | The agents' prompts, versioned. `v2` holds the rules the ledger uncovered |
| `CollectOpenings`, `BuildResume`, `CheckEmail`, `SendApplication` | The steps that are plain Java tasks |
| `Mailbox`, `JobPages`, `Outbox` | Where mail comes from, how pages are read and where applications go. Implement these to connect real accounts |
| `SampleWorld` | A made-up job market: a few job-alert and recruiter mails a day, with links to job pages |
| `StandInModels`, `SimulatedYou` | Stand-ins for the models and for you, so weeks of evidence take seconds |
| `Scout`, `JobScout` | Runs the workflow on a `LoomHost` with a clock that moves a day at a time, and prints the story from the ledger |

## Making it real

The example never touches a real account. To use it for real:

1. Put your own facts in `data/master-profile.json`.
2. Implement `Mailbox` over your mail provider (only job alerts and recruiter mail), and `JobPages` over HTTP for the
   job boards you trust.
3. Implement `Outbox` over your mail provider's send API. It must send at most once per key, because the runtime hands
   the same key to a retry.
4. Run with `--live` and real models. The script names `ollama/llama3.1:8b`, so install [Ollama](https://ollama.com) and
   pull that model, or change the `model:` lines.
5. Run it once a day, on a real clock, and answer the questions yourself (`TerminalYou`, or a channel to your phone).
   Expect weeks at `watch`. That is the point.

## Tests

```bash
mvn test
```

`StoryTest` runs the whole story and checks each act: the agents stay supervised at v1, earn `act` and `send` at v2,
and drop back after one reversal. `TasksTest` checks the guarantees in the table above. `StandInsTest` checks that the
stand-ins follow only what their prompts say, and that a line on a job page addressed to an AI changes nothing.
