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

The agents also learn. When you decide differently from them, you can say why in one line. After each run, each agent
rewrites its own notebook from its record, and decides itself what to keep. Nobody approves the notes. They are tested
instead: a rewritten notebook is a new agent, and before it decides anything it is replayed on the cases you already
decided, and keeps only the trust that replay earns. A sent email can't be taken back, so nothing goes out on notes
that haven't passed.

It runs with **no model, no key, no network and no mail**. Stand-in models answer the way a real model would, and
the outbox is a file. Pass `--live` to use real models through Ollama.

## Run it

```bash
make setup          # once, at the root of the checkout: installs the llm4j jars into ~/.m2
cd src/examples/job-scout
./run.sh            # the whole story, about 5 seconds
```

The story runs about three weeks of daily runs. A stand-in for you answers every question, so the evidence builds up
while you watch:

```text
Tue 17 Nov: 9 openings
  Kitepay        Staff Engineer, Event Platform       [alert, watch] agent would say apply, you said apply; you fixed the email before it went
  Pixelpeak      Staff Software Engineer, Orders      [alert, watch] agent would say apply, you said skip   ✗ disagree
  LuckyStack     Senior Java Engineer                 [alert, watch] agent would say apply, you said skip   ✗ disagree
  ...
    ✎ Scout rewrote its notebook (version 1); from the next run it is a new agent, tested first on your past cases:
        + - Skip betting, gambling and crypto companies.
        + - Skip any role with a 24x7 on-call rotation: the person no longer takes them.
    ✎ Writer rewrote its notebook (version 1); from the next run it is a new agent, tested first on your past cases:
        + - How I write: no "I hope this email finds you well!", no "thrilled", no exclamation marks. ...

Wed 18 Nov: 6 openings
  ...
    * Apply (alert): watch (a new record: epoch 2). the agent behind Apply changed (f765ec43 to b2c58ec6): test it on
      past cases: replay r1a1ede26680-6318 over 6 past cases: suggest needs 20 cases at a lower bound of 80%; ...
  ...
  Apply: scope alert moved from act to suggest (demoted): 1 reversals in the last 30 cases
  Send: scope alert moved from send to review (demoted): slip: history.last(20).count(reversed) >= 1 [1 vs 1]
```

What happens, in three acts:

1. **Week 1: the agents are watched, and learn from what you say.** The Scout proposes apply or skip for every opening,
   but you never see its proposal. You decide blind, so your answer is your own and the ledger can measure how often it
   would have been right. When you decide differently, you are asked why, after your answer is saved. Every time it is a
   job you would never apply to: a 24x7 on-call rotation, a betting or crypto company, five days a week in the office.
   You also rewrite the Writer's emails. After each day both agents rewrite their notebooks from their record, and the
   rules you never wrote down are in them within a few days.
2. **New notes are tested before they are trusted.** To Loom a rewritten notebook is a different agent, so its record
   starts again (a new *epoch*). Before its first case, Loom replays the cases you already decided under the new notes:
   it forks each past run at the decision, reads the rest from that run's journal, and stops as soon as the agent has
   proposed, so nothing is sent again. The agent keeps only the rung that replay earns, never more than the agent before
   it had. Then choosing jobs climbs from `watch` to `suggest` to `act`, and sending climbs from `review` to `send`. Each
   step waits for your approval, and a share of the cases keeps coming to you blind, for good.
3. **One mistake costs it.** An application goes out that nobody looked at, to a company you'd been told to wait six
   months for. You mark it as a mistake, with a note, and both ladders drop back a level. The Scout learns from your
   note, and its new notebook is tested again: it keeps `suggest`, and going back to `act` waits for you. Rolling a
   notebook back would change the notes, not the email. It has gone.

Then try it yourself:

| Command | What it does |
|---|---|
| `./run.sh today` | One day where **you** answer every question, at the terminal |
| `./run.sh days 7` | Seven more days with the stand-in answering |
| `./run.sh status` | Where each ladder stands |
| `./run.sh notebook` | What each agent has written in its notebook, and how many versions it has had |
| `./run.sh notebook rollback Scout 2` | Bring back version 2 of the Scout's notebook (a new version, tested like any other) |
| `./run.sh outbox` | Every application that went out, with its email and resume (nothing is ever mailed) |
| `./run.sh regret Ledgerly` | Mark the last application to a company as a mistake |
| `./run.sh reset` | Start again |

Everything is kept in `var/job-scout`: the run journals, the ledger (`autonomy/`, with every replay under
`autonomy/<decision>/replays`), the notebooks and every version of them (`notebook/`), the resumes and `outbox.json`.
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

## How the agents learn

Each agent that makes a decision keeps a notebook, written in the script as one line:

```loom
agent Scout {
    ...
    notebook { file: "notebook/scout.md"  shows: "title, company, source" }
}
```

1. **You say why.** When you decide differently from an agent (another choice, an edited or stopped email), Loom asks
   one optional question after your answer is saved: why? Your line goes into the ledger beside your answer.
2. **The agent rewrites its own notes.** After a run, `Scout.reflect()` shows each agent its notes and its *meter*:
   its rung on each ladder, where you decided differently, what you said, how you changed its drafts, and what was
   reversed. The meter is read from the ledger alone, and the only case fields it shows are the ones `shows:` names,
   so a line on a job page never reaches a notebook. The agent answers with its notebook as it wants it to read, and
   decides itself what to keep, merge or drop. A rewrite over the notebook's size bound is refused.
3. **New notes are tested, not approved.** The notebook is part of the agent's identity. Both decisions say
   `when the agent changes: test it on past cases`, and the host is built with `replayPastCases(true)`, so before the
   first case under new notes the recorded cases are replayed under them, and the agent starts on the rung that replay
   earns, at most the rung it had. Until then it is supervised. With no blind case to replay, it starts on the first
   rung, which is why the Writer goes back to `review` each time its notes change.

What a replay can't catch is a note that misleads the agent on something new, because the replay only covers what has
happened before. The blind checks that never stop and the slip rules catch that, after the fact. So does every
recruiter mail still coming to you.

Each opening is considered in a run of its own (the host runs `Consider` once per opening), because a replay forks a
past run at its decision, and a decision inside a loop of a longer run can't be forked.

## What code guarantees, whatever an agent says

| Guarantee | Where |
|---|---|
| A resume holds only facts from your master data. The Tailor picks ids, and an id that isn't there refuses the whole resume | [`BuildResume`](src/main/java/io/github/llm4j/examples/jobscout/BuildResume.java), [`data/master-profile.json`](data/master-profile.json) |
| An email must name the right company and role, and every number in it must appear in your master data | [`CheckEmail`](src/main/java/io/github/llm4j/examples/jobscout/CheckEmail.java) |
| At most 10 applications a day, each sent exactly once, even after a crash or a resume | [`SendApplication`](src/main/java/io/github/llm4j/examples/jobscout/SendApplication.java) |
| Mail and job pages are read by code, not by a model. A line on a page aimed at "AI assistants" changes nothing | [`CollectOpenings`](src/main/java/io/github/llm4j/examples/jobscout/CollectOpenings.java) |
| Only the runtime writes the ledger and the levels. No agent can read or change its own record | Loom |
| A notebook is shown only your words and the fields `shows:` names, never the mail or a job page | Loom (`Meter`) |
| A changed notebook decides nothing until a replay of your past cases has set its rung, and a replay never runs a step after the decision | Loom (`test it on past cases`) |

## How it is put together

| Part | What it is for |
|---|---|
| [`job-scout.loom`](job-scout.loom) | The workflow: `Daily` (reads the mail once a day), `Consider` (one opening, a run of its own), `Deliver` (one email), the agents with their notebooks, and both decisions |
| [`prompts/`](prompts) | The agents' prompts: the rules as first written down. What they learn goes in their notebooks |
| `CollectOpenings`, `BuildResume`, `CheckEmail`, `SendApplication` | The steps that are plain Java tasks |
| `Mailbox`, `JobPages`, `Outbox` | Where mail comes from, how pages are read and where applications go. Implement these to connect real accounts |
| `SampleWorld` | A made-up job market: a few job-alert and recruiter mails a day, with links to job pages |
| `StandInModels`, `SimulatedYou` | Stand-ins for the models and for you, so weeks of evidence take seconds |
| `Scout`, `JobScout` | Runs the workflow on a `LoomHost` with a clock that moves a day at a time, has the agents rewrite their notebooks after each day, and prints the story from the ledger |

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

`StoryTest` runs the whole story and checks each act: the agents learn the rules from what the person says, every new
notebook is replayed on past cases before it decides anything, they earn `act` and `send`, drop back after one
reversal, and keep only the rung the replay earns after learning from it. `TasksTest` checks the guarantees in the table above. `StandInsTest` checks that the
stand-ins follow only what their prompts say, and that a line on a job page addressed to an AI changes nothing.
