# A2A デモ: 予算超過の原因を、複数の社内エージェントに聞いて調べる

社内システム（会計・勤怠・経費・購買）がそれぞれ A2A サーバーとしてエージェントを公開し、
統合アシスタント（オーケストレーター）が依頼に応じて順番に、または同時に呼び出して答えをまとめるデモです。

```
                         ┌──────────────────────┐
  ブラウザ (Dev UI) ───▶ │ orchestrator          │  ADK for Java 1.16.0 + Gemini
                         │ (A2A クライアント)     │
                         └───┬────┬────┬────┬───┘
                   A2A (JSON-RPC)│    │    │
          ┌──────────────────┘    │    │    └──────────────────┐
          ▼                       ▼    ▼                       ▼
   accounting_agent     attendance_agent  expense_agent   purchasing_agent
   （会計）               （勤怠）          （経費）          （購買）
   A2A Java SDK 1.5.1 + Quarkus（4つとも同じイメージ。環境変数で役割を切り替え）
```

依頼「開発部の11月のコストが予算を超えた理由を調べて」に対して、次のように動くことを狙っています。

1. **順次**: まず会計エージェントに予実差異を聞く（結果を見ないと次に何を調べるか決まらない）
2. **並行**: 超過していた人件費と外注費・ソフトウェア費について、勤怠エージェントと購買エージェントに同時に聞く。旅費交通費は予算内なので、経費エージェントは呼ばない
3. **まとめ**: オーケストレーターが結果をつなげて原因を説明する

個々のエージェントの役割はプロンプトに書いていません。オーケストレーターは各サーバーの Agent Card を読み、どのエージェントを呼ぶかを LLM が判断します。

## 必要なもの

- Podman（`podman compose` が使えること）または Docker
- Gemini API キー（[Google AI Studio](https://aistudio.google.com/) で取得）

Java と Maven は不要です（コンテナ内でビルドします）。コンテナの Java は IBM Semeru Runtime（OpenJ9）の Java 21 です。

Java 25 で動かす場合は、2つの Dockerfile の `FROM` を次のように変えます。

- ビルド: `docker.io/library/maven:3.10-ibm-semeru-25-noble`
- 実行: `docker.io/library/ibm-semeru-runtimes:open-25-jre-noble`

あわせて、2つの `pom.xml` の `maven.compiler.release` を `25` にしてください（21 のままでも Java 25 上で動きます）。

## 起動

### 1. `.env` を作る

`.env.example` を `.env` という名前でコピーし、API キーを書き込みます。

```bash
cp .env.example .env          # Linux / macOS
```

```powershell
Copy-Item .env.example .env   # Windows（PowerShell）
```

```
GOOGLE_API_KEY=取得したAPIキー
GEMINI_MODEL=gemini-4-hydrogen
```

- `GEMINI_MODEL` を消すと `gemini-3.7-flash` を使います。
- `.env` は `podman compose` / `docker compose` が自動で読み込みます。API キーが入るので Git には入れないでください（`.gitignore` 済み）。
- Windows で編集するときは UTF-8 で保存してください。

### 2. 起動する

```bash
podman compose up --build -d
```

初回はイメージのビルドで依存ライブラリを取得するため、数分かかります。
`.env` を書き換えたときは、`podman compose up -d --force-recreate orchestrator` でオーケストレーターを作り直すと反映されます。

## 動作確認

### 1. モックの Agent Card を見る

```bash
curl -s http://localhost:8001/.well-known/agent-card.json | jq .
```

`supportedInterfaces`（A2A v1.0 用）と、`url` / `preferredTransport`（A2A v0.3 用）の両方が入っていれば OK です。

### 2. ログを表示しておく

別のターミナルで実行します。オーケストレーターとモックのログが時刻付きで流れます。

```bash
podman compose logs -f orchestrator accounting attendance expense purchasing
```

オーケストレーターは、LLM の呼び出しと A2A の呼び出しごとに1行ずつ出します。

```
[10:15:01.020] LLM 呼び出し開始（gemini-4-hydrogen）
[10:15:03.410] LLM 応答: ツール呼び出し [accounting_agent]
[10:15:03.415] A2A 呼び出し → accounting_agent: 開発部の2026年11月の予実差異を教えて
[10:15:05.430] A2A 応答 ← accounting_agent
[10:15:05.440] LLM 呼び出し開始（gemini-4-hydrogen）
[10:15:07.900] LLM 応答: ツール呼び出し [attendance_agent, purchasing_agent]
...
[10:15:12.300] LLM 応答: 文章（412文字）
```

（上は出力の形のイメージです）

### 3. Dev UI から話しかける

ブラウザで http://localhost:8000 を開き、エージェント（アプリ）の選択で `orchestrator` を選んで入力します。

| # | 入力 | 期待する動き |
| --- | --- | --- |
| 1 | 開発部の11月のコストが予算を超えた理由を調べて | 会計 → 勤怠と購買を同時に → まとめ。経費は呼ばれない |
| 2 | 開発部の11月の残業の状況を教えて | 勤怠だけが呼ばれる |
| 3 | 開発部の11月の経費精算と購買の状況をまとめて | 経費と購買が同時に呼ばれる |
| 4 | 今日の東京の天気は？ | どのエージェントも呼ばれない |

Dev UI のイベントやトレースの表示で、どのツール（エージェント）がどの順で呼ばれたかを確認できます。

### 4. 並行で動いたかをログで確かめる

各モックは応答する前に2秒待つようにしています。並行で呼ばれた場合、ログの「受信」の時刻がほぼ同じになります。

```
attendance-1  | [10:15:04.512] attendance_agent 受信: ...
purchasing-1  | [10:15:04.518] purchasing_agent 受信: ...
attendance-1  | [10:15:06.530] attendance_agent 応答完了
purchasing-1  | [10:15:06.533] purchasing_agent 応答完了
```

（上は出力の形のイメージです。時刻は実行ごとに変わります）

順番に呼ばれた場合は、片方の「応答完了」の後にもう片方の「受信」が来ます。

### （参考）LLM を通さずにモックを直接呼ぶ

モックは A2A v1.0 と v0.3 の両方を受け付けます。`A2A-Version` ヘッダーで切り替わります。

```bash
# A2A v1.0
curl -s http://localhost:8002 \
  -H 'Content-Type: application/json' -H 'A2A-Version: 1.0' \
  -d '{"jsonrpc":"2.0","id":1,"method":"SendMessage","params":{"message":{"messageId":"m1","role":"ROLE_USER","parts":[{"text":"開発部の11月の残業は？"}]}}}' | jq .

# A2A v0.3（ヘッダーなし。ADK for Java はこちらで通信する）
curl -s http://localhost:8002 \
  -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":1,"method":"message/send","params":{"message":{"kind":"message","messageId":"m1","role":"user","parts":[{"kind":"text","text":"開発部の11月の残業は？"}]}}}' | jq .
```

## 片付け

```bash
podman compose down
```

## ファイル構成

```
a2a-budget-demo/
├── compose.yaml              # シナリオのデータ（各モックの説明と応答）もここに書いている
├── mock-agent/               # モックの A2A サーバー（Quarkus + A2A Java SDK 1.5.1）
│   ├── Dockerfile
│   ├── pom.xml
│   └── src/main/
│       ├── java/com/example/mock/MockAgent.java
│       └── resources/application.properties
└── orchestrator/             # オーケストレーター（ADK for Java 1.16.0 + Dev UI）
    ├── Dockerfile
    ├── pom.xml
    └── src/main/java/com/example/orchestrator/OrchestratorApp.java
```

## 実装のポイント

### A2A のバージョン: サーバーは v1.0 と v0.3 の両対応

ADK for Java は最新の 1.16.0 でも、A2A のクライアントとして A2A Java SDK 0.3.2（A2A v0.3）を使っています。
そこでモックは A2A Java SDK 1.5.1 の `a2a-java-sdk-reference-multiversion-jsonrpc` を使い、v1.0 と v0.3 の両方を受け付けるようにしています。

両対応にするために、モック側で次の2つを追加しています。

- v1.0 の Agent Card に、v0.3 のクライアントが読む `url` と `preferredTransport` を入れる
- v0.3 用の Agent Card（`AgentCard_v0_3`）も CDI の Bean として用意する。公開されるのは v1.0 の Card ですが、v0.3 のリクエストを処理する部分がこの Bean を必要とします

ADK for Java が A2A v1.0 に対応したら、オーケストレーター側を差し替えるだけで、モックはそのまま使えます。

### サブエージェントではなくツールとして持たせる

ADK の `subAgents` に入れると、処理がそのエージェントに引き渡され（transfer）、結果を受け取ってまとめることができません。
`AgentTool` で包んでツールにすることで、ルートの LLM が関数のように呼び出し、結果を受け取って次を判断できるようにしています。

### 並行実行のためのラッパー

LLM が1回の応答で複数のツールを同時に呼び出しても、ADK for Java の既定の設定では、スレッドを止めて待つツール（A2A の呼び出し）は1つずつ実行されます。
`ParallelAgentTool` で別スレッドで実行するようにして、実際に並行で動くようにしています。

なお、同時に呼び出すかどうかは LLM が決めます。モデルや入力の言い回しによっては、順番に呼び出すこともあります。

### Dev UI のバインド先

ADK の Dev UI は既定で 127.0.0.1 で待ち受けるため、コンテナの外から見えません。`SERVER_ADDRESS=0.0.0.0` を指定しています。

## うまく動かないとき

### Dev UI で入力しても返事がない

`podman compose logs orchestrator` で、どこまで進んだかを確認します。

| 最後に出ているログ | 考えられる原因 |
| --- | --- |
| 「LLM 呼び出し開始」が出ていない | 入力がエージェントに届いていない。Dev UI で `orchestrator` を選んでいるか、ブラウザを再読み込みして確認 |
| 「LLM 呼び出し開始」のまま進まない | Gemini API に届いていないか、応答に時間がかかっている。社内プロキシなどでコンテナから外に出られない場合や、思考に時間をかけるモデルの場合に起こる。`GEMINI_MODEL` を Flash 系に変えて切り分ける |
| 「LLM 呼び出しエラー」が出ている | エラー文を確認。API キーの誤り、モデル名の誤り、利用枠の超過など |
| 「A2A 呼び出し」の後に「A2A 応答」が出ない | モック側の問題。120秒でタイムアウトしてエラーが出る。モックのログを確認 |
| 「LLM 応答: 文章」まで出ている | 回答はできている。Dev UI の表示の問題なので再読み込みする |

API キーでモデルが使えるかは、次のコマンドで確認できます（何も出なければ、そのキーでは使えません）。

```bash
curl -s "https://generativelanguage.googleapis.com/v1beta/models?key=$GOOGLE_API_KEY" | grep hydrogen
```

```powershell
curl.exe -s "https://generativelanguage.googleapis.com/v1beta/models?key=<APIキー>" | Select-String hydrogen
```

### そのほか

- **入力後に `NoClassDefFoundError: com/fasterxml/jackson/core/StreamReadConstraints` が出る**: Jackson のバージョンが混ざっています。`orchestrator/pom.xml` で jackson-bom を読み込んでそろえています（ADK の Dev UI が使う zjsonpatch が古い jackson-core 2.14 を持ち込むため）

- **起動時に「.env に GOOGLE_API_KEY を設定してください」と出る**: `.env` がない、またはキーが空です。`.env` が `compose.yaml` と同じフォルダーにあるか確認してください
- **Dev UI でモデルのエラーになる**: `GEMINI_MODEL` に、[Gemini API のモデル一覧](https://ai.google.dev/gemini-api/docs/models)にあるモデル名を指定してください
- **オーケストレーターが「起動待ち」を繰り返す**: `podman compose logs accounting` などでモックが起動しているか確認してください
- **イメージの取得で止まる（Podman）**: Dockerfile ではイメージ名を `docker.io/library/...` と完全な形で書いています。社内プロキシがある場合は Podman の設定を確認してください
