package com.example.mock;

import java.time.LocalTime;
import java.util.List;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;

import org.a2aproject.sdk.compat03.spec.AgentCapabilities_v0_3;
import org.a2aproject.sdk.compat03.spec.AgentCard_v0_3;
import org.a2aproject.sdk.compat03.spec.AgentSkill_v0_3;
import org.a2aproject.sdk.server.PublicAgentCard;
import org.a2aproject.sdk.server.agentexecution.AgentExecutor;
import org.a2aproject.sdk.spec.AgentCapabilities;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.AgentInterface;
import org.a2aproject.sdk.spec.AgentSkill;
import org.a2aproject.sdk.spec.TextPart;
import org.a2aproject.sdk.spec.TransportProtocol;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * 社内システムのモック A2A エージェント。
 * 1つのアプリを環境変数で「会計」「勤怠」「経費」「購買」に切り替えて使う。
 * LLM は使わず、決まった文章を返すだけ。
 */
@ApplicationScoped
public class MockAgent {

    @ConfigProperty(name = "mock.agent.name")
    String agentName;

    @ConfigProperty(name = "mock.agent.description")
    String agentDescription;

    @ConfigProperty(name = "mock.agent.url")
    String agentUrl;

    @ConfigProperty(name = "mock.skill.name")
    String skillName;

    @ConfigProperty(name = "mock.skill.description")
    String skillDescription;

    @ConfigProperty(name = "mock.response")
    String response;

    @ConfigProperty(name = "mock.delay-ms")
    long delayMs;

    /** /.well-known/agent-card.json で公開される Agent Card（A2A v1.0） */
    @Produces
    @PublicAgentCard
    public AgentCard agentCard() {
        String jsonrpc = TransportProtocol.JSONRPC.asString();
        return AgentCard.builder()
                .name(agentName)
                .description(agentDescription)
                .version("1.0.0")
                // A2A v1.0 クライアント向けの接続先
                .supportedInterfaces(List.of(new AgentInterface(jsonrpc, agentUrl)))
                // A2A v0.3 クライアント（ADK for Java）向けの接続先
                .url(agentUrl)
                .preferredTransport(jsonrpc)
                .capabilities(AgentCapabilities.builder()
                        .streaming(false)
                        .pushNotifications(false)
                        .build())
                .defaultInputModes(List.of("text"))
                .defaultOutputModes(List.of("text"))
                .skills(List.of(AgentSkill.builder()
                        .id(agentName + "_skill")
                        .name(skillName)
                        .description(skillDescription)
                        .tags(List.of("mock"))
                        .build()))
                .build();
    }

    /**
     * A2A v0.3 で受け付けるための Agent Card。
     * multiversion モジュールでは v0.3 用の Card も必要になる（公開されるのは上の v1.0 の Card）。
     */
    @Produces
    @PublicAgentCard
    public AgentCard_v0_3 agentCardV03() {
        return new AgentCard_v0_3.Builder()
                .name(agentName)
                .description(agentDescription)
                .version("1.0.0")
                .url(agentUrl)
                .preferredTransport(TransportProtocol.JSONRPC.asString())
                .capabilities(new AgentCapabilities_v0_3.Builder().build())
                .defaultInputModes(List.of("text"))
                .defaultOutputModes(List.of("text"))
                .skills(List.of(new AgentSkill_v0_3.Builder()
                        .id(agentName + "_skill")
                        .name(skillName)
                        .description(skillDescription)
                        .tags(List.of("mock"))
                        .build()))
                .build();
    }

    /** リクエストを受けたときの処理 */
    @Produces
    public AgentExecutor agentExecutor() {
        return (context, emitter) -> {
            log("受信: " + context.getUserInput(" "));

            // タスクを作成 → 作業中 → 成果物（Artifact）を追加 → 完了
            if (context.getTask() == null) {
                emitter.submit();
            }
            emitter.startWork();
            sleep(delayMs);
            emitter.addArtifact(List.of(new TextPart(response)));
            emitter.complete();

            log("応答完了");
        };
    }

    private void log(String message) {
        System.out.printf("[%s] %s %s%n", LocalTime.now(), agentName, message);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
