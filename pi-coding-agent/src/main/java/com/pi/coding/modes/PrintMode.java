package com.pi.coding.modes;

import com.pi.ai.stream.AssistantMessageEvent;
import com.pi.ai.util.PiJson;
import com.pi.coding.session.AgentSession;
import com.pi.coding.session.AgentSessionEvent;

import java.io.PrintStream;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/**
 * Non-interactive print (-p) and JSONL event stream (--mode json) modes.
 */
public final class PrintMode {

    private PrintMode() {
    }

    public static void runText(AgentSession session, String prompt, PrintStream out) throws InterruptedException {
        CountDownLatch settled = new CountDownLatch(1);
        final boolean[] printedHeading = {false};

        Runnable unsub = session.subscribe(event -> {
            if (event instanceof AgentSessionEvent.MessageUpdate mu
                    && mu.assistantMessageEvent() instanceof AssistantMessageEvent.TextDelta td) {
                out.print(td.delta());
                out.flush();
                printedHeading[0] = true;
            } else if (event instanceof AgentSessionEvent.ToolExecutionStart ts) {
                if (printedHeading[0]) {
                    out.println();
                    printedHeading[0] = false;
                }
                System.err.println("[tool] " + ts.toolName() + " " + ts.args());
            } else if (event instanceof AgentSessionEvent.AutoRetryStart retry) {
                System.err.println("\n[retry " + retry.attempt() + "/" + retry.maxAttempts() + "] "
                        + retry.errorMessage() + " (waiting " + retry.delayMs() + "ms)");
            } else if (event instanceof AgentSessionEvent.CompactionStart cs) {
                System.err.println("\n[compaction:" + cs.reason() + "] Compacting older conversation...");
            } else if (event instanceof AgentSessionEvent.CompactionEnd ce) {
                System.err.println("[compaction:" + ce.reason() + "] "
                        + (ce.compacted()
                        ? "Done (tokensBefore=" + ce.tokensBefore() + (ce.willRetry() ? ", retrying..." : "") + ")"
                        : "Skipped"));
            } else if (event instanceof AgentSessionEvent.LoopGuardTriggered lg) {
                System.err.println("\n[loop-guard:" + lg.guardType() + "] " + lg.reason());
            } else if (event instanceof AgentSessionEvent.MessageEnd me) {
                if (me.message() instanceof Map<?, ?> m && "assistant".equals(m.get("role"))) {
                    Object stopReason = m.get("stopReason");
                    if ("length".equals(stopReason)) {
                        System.err.println("\n[truncated] Response hit max_tokens limit (stopReason=length).");
                    } else if ("error".equals(stopReason)) {
                        System.err.println("\n[error] " + m.get("errorMessage"));
                    } else if ("aborted".equals(stopReason)) {
                        System.err.println("\n[aborted] " + m.get("errorMessage"));
                    }
                }
            } else if (event instanceof AgentSessionEvent.AgentSettled) {
                if (printedHeading[0]) {
                    out.println();
                }
                settled.countDown();
            }
        });

        try {
            session.prompt(prompt);
            settled.await();
        } finally {
            unsub.run();
        }
    }

    public static void runJson(AgentSession session, String prompt, PrintStream out) throws InterruptedException {
        CountDownLatch settled = new CountDownLatch(1);
        Runnable unsub = session.subscribe(event -> {
            synchronized (out) {
                out.println(PiJson.stringify(event.toWireMap()));
                out.flush();
            }
            if (event instanceof AgentSessionEvent.AgentSettled) {
                settled.countDown();
            }
        });
        try {
            session.prompt(prompt);
            settled.await();
        } finally {
            unsub.run();
        }
    }
}
