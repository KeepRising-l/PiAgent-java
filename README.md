# pi-java

Java 17 Maven multi-module replication of [Pi (`earendil-works/pi`)](https://github.com/earendil-works/pi).

## Module Architecture

```text
pi-coding-agent   (AgentSession, 4 core tools, tree JSONL SessionManager, Compaction, CLI & RPC)
       │
       ▼
pi-agent-core     (Two-level AgentLoop, parallel/sequential tools, steering & follow-up queues, hooks)
       │
       ▼
pi-ai             (Unified Message/ContentBlock model, EventStream, OpenAI SSE client, Faux provider)
```

## Build & Test

```bash
mvn test
mvn package
```

## Run Modes

1. **Offline Demo (`--faux`)**

```bash
java -jar pi-coding-agent/target/pi-coding-agent.jar --faux -p "hello"
```

2. **Interactive CLI**

```bash
set OPENAI_API_KEY=sk-...
java -jar pi-coding-agent/target/pi-coding-agent.jar --model gpt-4o-mini
```

3. **Print / JSONL Event Stream**

```bash
java -jar pi-coding-agent/target/pi-coding-agent.jar --faux --mode json "hello"
```

4. **Strict LF-framed JSONL RPC Mode**

```bash
java -jar pi-coding-agent/target/pi-coding-agent.jar --faux --mode rpc --no-session
```
