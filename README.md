# agent-talk-android

Android 端末から [agent-talkd](https://github.com/miyabi-sunny-side/agent-talkd) へ接続し、Herdr 内の AI エージェント（Codex・Claude Code・Antigravity CLI など）を操作するネイティブ Android クライアントです。

## 概要

一覧画面は `承認待ち` → `Sub稼働` → `実行中` → `完了` → `待機` の優先順で pane を並べます。状態フィルタ・1 行要約・`Sub×N` バッジ・`ready N件` バッジを備え、起動プリセットからの新規起動にも対応します。誤操作を防ぐため一覧行に pane 終了ボタンは置かず、承認待ち行の即時操作は「OK (Enter)」と「開く」の 2 択のみです。

詳細画面は 1 行ヘッダ（戻る・pane 切替ボトムシート・状態と Sub バッジ・`⋮` メニュー）、左右スワイプによる pane 切替、展開式サブエージェント X-ray カードで構成されます。名前変更・task-server ラベル紐付け・確認ダイアログ付き `pane.close` は `⋮` メニューから実行できます。

詳細の本文は `GET /api/agents/{id}/conversation` による構造化会話表示と、`GET /api/agents/{id}/terminal/ws` による ANSI カラー対応のネイティブ生端末ビューを行き来できます。生端末は既定で閲覧モード（`observe`）として開き、単一スロットで操作モード（`control`）へ切替可能です。生端末表示中のみ最小限の Extra Keys バー（`Enter`・`Esc`・`Ctrl+C`・`↑`・`↓`・`Tab`）を表示します。下部入力欄では `GET /api/snippets` からのワンタップ挿入（`{{repo}}`・`{{branch}}`・`{{task}}` などの変数差し込み候補付き）とテキスト送信、`task-server` 紐付け連携を利用できます。

複数サーバーの登録と優先 URL（LAN など）⇄ 予備 URL（Tailscale など）の自動フォールバック、Sumi ダーク / Kinari ライト / システム追従の 3 択テーマ、GitHub Releases の `SHA256SUMS` 検証付き `PackageInstaller` 自己更新にも対応しています。

バックグラウンド監視を有効にしている間は `ForegroundService`（`dataSync`）で `GET /api/events`（SSE）を常駐購読し、切断時は指数バックオフと LAN ⇄ Tailscale フォールバックで自動再接続します。通知チャンネルは「承認待ち」「完了」「接続常駐」に分離され、サブエージェント稼働中の偽完了通知を抑止して稼働中サブエージェントが 0 件の真の完了時のみ通知します。承認待ち通知のアクションは「OK (Enter)」（アプリを開かず `POST /api/keys` へ `enter` を送信）と「開く」（対象 pane の詳細画面へ遷移）の 2 択です。

## 導入と更新

Android 12 以上（`minSdk = 31`）の端末で動作します。[GitHub Releases](https://github.com/miyabi-sunny-side/agent-talk-android/releases/latest) から `agent-talk-android-vX.Y.Z.apk` をダウンロードしてインストールし、右上のメニューから「設定」を開いてください。LAN または Tailscale で到達できる `agent-talkd` の URL（例: `http://agent-talk.local:5002`）と任意の予備 URL を入力し、「保存して接続テスト」を実行すると利用できます。

新しいバージョンが公開されたら、メニューまたは設定画面の「新バージョンの確認」から `SHA256SUMS` 検証付きで更新できます（初回のみ Android の提供元許可が必要です）。

## ソースからのビルド

JDK 17 と Android SDK（`compileSdk = 37`、`build-tools;36.0.0`）が必要です。

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug
./gradlew assembleRelease
```

`assembleRelease` は既定でデバッグ鍵を使います。リリース鍵で署名する場合は、`ANDROID_KEYSTORE_PATH`・`ANDROID_KEYSTORE_PASSWORD`・`ANDROID_KEY_ALIAS`・`ANDROID_KEY_PASSWORD` を環境変数で指定してください。

## ライセンス

[MIT](LICENSE)
