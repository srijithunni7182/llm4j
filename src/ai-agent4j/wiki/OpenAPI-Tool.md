# OpenAPI Tool

Give an agent the operations of a REST API you chose, straight from its OpenAPI 3 description, without writing a `Tool`
class for each one.

> **This lives in its own module now.** Since 6.3.0 the OpenAPI tool is not part of the core `ai-agent4j` library. Add
> [`ai-agent4j-tools-openapi`](../../tools/extras/ai-agent4j-tools-openapi/README.md) when you want it. The OpenAPI
> parser it needs brings about forty jars of its own, and keeping it out of the core keeps every other application
> small. The old core classes in `io.github.llm4j.agent.tools.openapi` (`OpenAPITool`, `OpenAPIParser`, ...) were
> removed; how to move is under [Moving from the old core classes](#moving-from-the-old-core-classes).

## 1. Add the module

```xml
<dependency>
    <groupId>io.github.srijithunni7182</groupId>
    <artifactId>ai-agent4j-tools-openapi</artifactId>
    <version>${llm4j.version}</version>
</dependency>
```

In Loom you need nothing: `weave` bundles the module, so `use: openapi` works out of the box.

## 2. One tool per operation

One description usually holds both reads (`GET /pet/{petId}`) and changes (`POST /pet`). They do different things, so
each operation you want becomes its own tool, with its own effect and, in Loom, its own approval:

```java
import io.github.llm4j.tools.openapi.OpenApiKind;

Tool getPet = new OpenApiKind().create("Pet_get", Map.of(
        "spec", "specs/petstore.json",          // a path or an https address; JSON or YAML
        "operation", "getPetById",              // the operationId
        "base_url", "https://petstore3.swagger.io/api/v3"), Path.of("."));

ReActAgent agent = ReActAgent.builder()
        .llmClient(client)
        .addTool(getPet)
        .build();

AgentResult result = agent.run("Is pet 1 still available?");
```

The tool's arguments are that operation's own parameters, typed from the description (`petId` is a whole number), plus
`body` for an operation that takes one. An argument the operation does not have is refused before any request is made.

In a Loom script, `weave connect openapi` reads the description and writes the declarations for you:

```text
tool Pet_get { use: openapi  spec: "specs/petstore.json"  operation: "getPetById"  effect: reads }
tool Pet_add { use: openapi  spec: "specs/petstore.json"  operation: "addPet"  effect: changes }
agent Shop { tools: [Pet_get, Pet_add]  approve: [Pet_add] }
```

## 3. Credentials

Put the credential in a header or a query parameter:

```java
Map.of("spec", "specs/flights.json", "operation", "getFlights",
       "auth_query", "access_key", "auth_value", System.getenv("AVIATION_STACK_API_KEY"))

Map.of("spec", "specs/crm.json", "operation", "listContacts",
       "auth_header", "Authorization", "auth_value", "Bearer " + token)
```

When the API must be called **as the person the agent works for** (an OAuth token that expires), hand the tool a
`CredentialSource` instead. It is asked for on every request, so a refreshed token is used at once; a `401` asks it once
more, and a second refusal fails as `credential_rejected` with the server's challenge (secrets removed):

```java
CredentialSource token = new CredentialSource() {
    public String get() { return "Bearer " + tokens.accessTokenFor(userId); }
    public void rejected() { tokens.dropAccessToken(userId); }
};
Tool contacts = new OpenApiKind().create("Contacts",
        Map.of("spec", "specs/crm.json", "operation", "listContacts", "auth_header", "Authorization"),
        Map.of("auth_value", token), Path.of("."), EffectContext.noop());
```

- `rejected()` is called when the server answers `401`; the source can drop the old token before it is asked again.
- A credential from a source is only sent over `https://` (or to this machine).
- A token is never in an error or a log, and is masked if the API echoes it.

In Loom this is `auth_value: invoker.token`; see "Running as the person who runs the workflow" in the Loom guide.

## What the module guards

- Every call goes through the same HTTP layer as the `http` tool: address rules (no private or cloud-metadata address
  unless you name it in `base_url`), timeouts, size caps, and retries that know "never sent" from "may have been
  delivered".
- The description is untrusted text. The parser never fetches anything itself; the module reads the description and each
  external `$ref` through the guarded layer.
- A long or binary answer can be kept whole on disk with `save_dir`, instead of filling the model's context.

Every option is listed in the [module README](../../tools/extras/ai-agent4j-tools-openapi/README.md#options-and-arguments).

## Moving from the old core classes

| Before (core, up to 6.2.0) | Now (`ai-agent4j-tools-openapi`) |
|---|---|
| `OpenAPITool.builder().name(n).specLocation(s).build()`, one tool for every endpoint | `new OpenApiKind().create(n, Map.of("spec", s, "operation", id), baseDir)`, one tool per operation |
| The model passed `endpoint`, `method`, `parameters`, `body` | The operation's own typed parameters, plus `body` |
| `.apiKeyAuth(name, key)` | `"auth_query", name, "auth_value", key` |
| `.headerAuth(name, value)` | `"auth_header", name, "auth_value", value` |
| `.headerAuth(name, credentialSource)` | the `lateBound` map: `Map.of("auth_value", credentialSource)` |
| `.apiKeyAuth(name, SecretRef)` | resolve the secret yourself, or use `secret.NAME` in a Loom script |

If you need the old all-endpoints shape for a while, leave out `operation`: the tool then exposes every operation with
the old arguments. `weave audit` reports it (LA34), because it gives the model the whole API under one effect.

---

*Related: [MCP Integration](MCP-Integration.md) · [Tools catalog](../../../docs/TOOLS_CATALOG.md)*
