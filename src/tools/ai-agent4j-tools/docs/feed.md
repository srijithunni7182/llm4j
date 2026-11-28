# `feed`

[← all tools](README.md)

Reads one RSS or Atom feed (RSS 2.0, RSS 1.0 as arXiv publishes it, or Atom) and returns its newest items as plain text. The
address is written in the script, never chosen by a model, and the request goes through the guarded HTTP layer to that host
only. Everything a feed says was written by someone else: the audit counts an agent with a `feed` tool as reading
untrusted content, and a script that reads a feed with `use` and hands the items to an agent should screen them first
([`scan`](scan.md) with `rules: injection`).

## From Java

```java
Tool news = new FeedKind().create("News", Map.of("url", "https://news.ycombinator.com/rss", "max_items", "10"), Path.of("."));
news.execute(Map.of());   // {"feed": "...", "count": 10, "items": [{"title", "link", "published", "text"}, ...]}
```

## From a Loom script

```text
tool News   { use: feed  url: "https://news.ycombinator.com/rss"  max_items: 10 }
tool Screen { use: scan  rules: "injection" }

workflow Digest() {
    use News() -> feed
    use Screen(text = "{feed.items}") -> found
    alt (found.count > 0) { halt "The feed holds {found.count} injection markers; not summarised." }
    delegate "Summarise these headlines: {feed.items}" to Writer -> digest
    return digest
}
```

## Options

| Option | Meaning |
|---|---|
| `url` | The feed's address; `https://` only. Required |
| `max_items` | Most items returned, default 20, at most 200. A call can ask for fewer with `max` |
| `max_text` | Most characters of an item's text, default 4000, between 100 and 50000 |
| `max_bytes` | Largest feed read, default 2m, at most 16m; a larger one is refused |

The call takes nothing, or `max`: how many items.

## The result

```json
{"feed": "https://news.ycombinator.com/rss", "count": 2,
 "items": [{"title": "…", "link": "https://…", "published": "Sat, 28 Nov 2026 03:19:20 +0000", "text": "…"}]}
```

An item's `text` is its content (or, failing that, its summary or description) with tags removed and character references
decoded, cut to `max_text`. A feed that declares a document type is refused, so no entity is ever expanded and nothing
outside the feed is read. Loopback, private and cloud-metadata addresses are refused, as for every tool that reaches the
network, and a redirect may not leave the feed's host.
