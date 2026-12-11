package com.example.orchestrator;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import com.google.adk.a2a.agent.RemoteA2AAgent;
import com.google.adk.agents.BaseAgent;
import com.google.adk.agents.LlmAgent;
import com.google.adk.models.LlmResponse;
import com.google.genai.types.Content;
import com.google.genai.types.FunctionCall;
import com.google.genai.types.Part;
import com.google.adk.tools.AgentTool;
import com.google.adk.tools.BaseTool;
import com.google.adk.tools.ToolContext;
import com.google.adk.web.AdkWebServer;

import io.a2a.A2A;
import io.a2a.client.Client;
import io.a2a.client.config.ClientConfig;
import io.a2a.client.transport.jsonrpc.JSONRPCTransport;
import io.a2a.client.transport.jsonrpc.JSONRPCTransportConfig;
import io.a2a.spec.AgentCard;
import io.a2a.spec.AgentSkill;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;

/**
 * 統合アシスタント（オーケストレーター）。
 * 各社内システムの A2A エージェントをツールとして持ち、
 * どれを、どの順番で（あるいは同時に）呼ぶかを LLM が決める。
 */
public class OrchestratorApp {

    // 個々のエージェントの役割は書かない（Agent Card から読み取らせる）
    private static final String INSTRUCTION = """
            あなたは社内の業務アシスタントです。
            使えるツールは、社内システムごとに用意されたエージェントです。
            ツールの説明を読み、依頼に答えるのに必要なツールだけを使ってください。

            - ある結果を見ないと次に何を調べるか決まらない場合は、先にそのツールを呼び、
              結果を見てから次を決めてください。
            - 互いに依存しない問い合わせは、1回の応答で複数のツールを同時に呼び出してください。
            - 最後に、ツールから得た情報だけを根拠に、要因と数字を日本語で簡潔にまとめてください。
            - どのツールにも当てはまらない依頼には、ツールを使わずに答えてください。
            """;

    public static void main(String[] args) {
        String model = System.getenv().getOrDefault("GEMINI_MODEL", "gemini-3.7-flash");
        String agentUrls = System.getenv().getOrDefault("AGENT_URLS", "http://localhost:8080");

        List<BaseTool> tools = new ArrayList<>();
        for (String url : agentUrls.split(",")) {
            tools.add(new ParallelAgentTool(createRemoteAgent(url.trim())));
        }

        LlmAgent orchestrator = LlmAgent.builder()
                .name("orchestrator")
                .model(model)
                .description("社内システムのエージェントを組み合わせて依頼に答える統合アシスタント")
                .instruction(INSTRUCTION)
                .tools(tools)
                // 処理の流れをログで追えるようにする（動作には影響しない）
                .beforeModelCallbackSync((ctx, request) -> {
                    log("LLM 呼び出し開始（" + model + "）");
                    return Optional.empty();
                })
                .afterModelCallbackSync((ctx, response) -> {
                    if (!response.partial().orElse(false)) {
                        log("LLM 応答: " + summarize(response));
                    }
                    return Optional.empty();
                })
                .onModelErrorCallbackSync((ctx, request, error) -> {
                    log("LLM 呼び出しエラー: " + error);
                    return Optional.empty();
                })
                .build();

        log("起動しました。モデル: " + model);
        // Dev UI を起動（SERVER_ADDRESS / SERVER_PORT 環境変数で待ち受け先を指定）
        AdkWebServer.start(orchestrator);
    }

    /** LLM の応答が「ツール呼び出し」か「文章」かを1行で表す */
    private static String summarize(LlmResponse response) {
        if (response.errorMessage().isPresent()) {
            return "エラー " + response.errorCode().map(Object::toString).orElse("") + " "
                    + response.errorMessage().get();
        }
        List<Part> parts = response.content().flatMap(Content::parts).orElse(List.of());
        List<String> calls = parts.stream()
                .flatMap(p -> p.functionCall().flatMap(FunctionCall::name).stream())
                .toList();
        if (!calls.isEmpty()) {
            return "ツール呼び出し " + calls;
        }
        String text = parts.stream()
                .flatMap(p -> p.text().stream())
                .collect(Collectors.joining());
        return "文章（" + text.length() + "文字）";
    }

    private static void log(String message) {
        System.out.printf("[%s] %s%n", LocalTime.now(), message);
    }

    /** Agent Card を取得し、リモートの A2A エージェントを ADK のエージェントとして包む */
    private static BaseAgent createRemoteAgent(String baseUrl) {
        AgentCard card = fetchAgentCard(baseUrl);
        try {
            Client client = Client.builder(card)
                    .withTransport(JSONRPCTransport.class, new JSONRPCTransportConfig())
                    .clientConfig(new ClientConfig.Builder().setStreaming(false).build())
                    .build();
            return RemoteA2AAgent.builder()
                    .name(card.name())
                    .description(describe(card))
                    .agentCard(card)
                    .a2aClient(client)
                    .build();
        } catch (Exception e) {
            throw new IllegalStateException("A2A クライアントを作れません: " + baseUrl, e);
        }
    }

    /** Agent Card の説明とスキルを、LLM に渡すツールの説明文にする */
    private static String describe(AgentCard card) {
        StringBuilder sb = new StringBuilder(card.description());
        for (AgentSkill skill : card.skills()) {
            sb.append("\n- ").append(skill.name()).append(": ").append(skill.description());
        }
        return sb.toString();
    }

    /** モックの起動を待ちながら Agent Card を取得する */
    private static AgentCard fetchAgentCard(String baseUrl) {
        for (int i = 1; i <= 30; i++) {
            try {
                AgentCard card = A2A.getAgentCard(baseUrl);
                System.out.println("Agent Card を取得: " + baseUrl + " -> " + card.name());
                return card;
            } catch (Exception e) {
                System.out.println("起動待ち: " + baseUrl + " (" + i + "/30)");
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        throw new IllegalStateException("Agent Card を取得できません: " + baseUrl);
    }

    /**
     * AgentTool を別スレッドで実行するラッパー。
     * ADK for Java の既定では、スレッドを止めて待つツール（A2A 呼び出しなど）は
     * LLM が同時に呼び出しても1つずつ実行されるため、ここで並行にする。
     */
    static class ParallelAgentTool extends AgentTool {

        ParallelAgentTool(BaseAgent agent) {
            super(agent, false);
        }

        @Override
        public Single<Map<String, Object>> runAsync(Map<String, Object> args, ToolContext toolContext) {
            return super.runAsync(args, toolContext)
                    .subscribeOn(Schedulers.io())
                    // A2A の呼び出しが返ってこない場合に、止まったままにならないようにする
                    .timeout(120, TimeUnit.SECONDS)
                    .doOnSubscribe(d -> log("A2A 呼び出し → " + name() + ": " + args.get("request")))
                    .doOnSuccess(r -> log("A2A 応答 ← " + name()))
                    .doOnError(e -> log("A2A エラー ← " + name() + ": " + e));
        }
    }
}
