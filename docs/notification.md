# 通知の仕組み

app がどの会話の、どのイベントを利用者へ通知するかをまとめる。記述はイベントリスナの自動登録 (`android:set-event`) を入れた時点のものである。

## 通知に使う会話

app が通知する会話は 2 種類ある。固定の `android:guide` と、利用者が画面で登録したイベントリスナの会話である。もう 1 つ `android:set-event` を受けるが、これは通知しない会話で、リスナを登録するための入口である。

### android:guide

- id は `app/build.gradle.kts` に書いた固定値で、実行時に変える手段は無い。
- 会話は app が用意する。server へつなぐたびに `PUT /conversations/android:guide` を送る。
- app はこの会話へ入力も文も送らない。会話に文を載せるのは app の外である。[#6](https://github.com/ansanloms/todaimori-android-client/issues/6) によると、旅行の決行中の案内は別の client が回す定期実行から届いている。
- この会話で実行は起きない。会話を作るときに `model` と `effort` を渡しているが、使われない。

### イベントリスナの会話

- 会話は、利用者が画面でリスナを登録するときに決まる。id の欄には app が発行した値が入っており、利用者が書き換えられる。
- 会話の設定 (`model`・`effort`・システムプロンプト) も同じ画面で決める。設定は server の会話が持ち、app の外からも書き換えられる。
- 出来事が起きると、app はその出来事に登録されたリスナの会話へ、登録したプロンプトを入力として送る。出来事は Bluetooth の音声機器 (A2DP) をつないだことと、時報 (毎正時) の 2 つである。
- app が時報を送るのは、下の「通知が届く期間」のあいだだけである。app が電池の最適化の対象のままだと、送る時刻が正時から最大 1 時間ほど遅れることがある。対象から外してあれば、正時に送る。
- server との接続が切れているあいだに起きた出来事は、つなぎ直してから送る。理由: 先に送ると、応答のイベントを受け取れない。
- 入力を送った会話が server に無いときは、app がそのリスナを端末から消す。ほかの失敗では消さず、入力も送り直さない。

### android:set-event

- id は `android:set-event` で固定である。会話は app が用意する。server へつなぐたびに `PUT /conversations/android:set-event` を送る。
- この会話の `message.posted` は通知も読み上げもしない。`message.text` を JSON として読み、イベントリスナを追加・更新・削除する。結果は logcat にだけ残す。
- 1 通が 1 件の操作である。`message.text` の全体を JSON オブジェクトとして読む (前後の空白は除く。`{表示|よみ}` は展開しない)。
  - 追加・更新: `{"op": "upsert", "key": "morning", "conversationId": "android:listener-morning", "event": "HOURLY", "prompt": "時刻を伝えろ", "config": {"model": "haiku", "effort": "low", "systemPrompt": "..."}}`
  - 削除: `{"op": "remove", "key": "morning"}`
- 検証に 1 つでも外れたら、何も変えずに捨てる。
  - `op` は `upsert` か `remove`。
  - `key` は空でなく 128 文字以内。
  - `upsert` の `conversationId` は英数字で始まり、英数字と `.` `_` `:` `-` だけの 128 文字以内。
  - `upsert` の `event` は `BLUETOOTH_CONNECTED` か `HOURLY`。
  - `upsert` の `prompt` は空白だけでない。
  - `config` は省略できる。あるなら JSON オブジェクト。
- `upsert` に `config` があるときだけ、app が `PUT /conversations/{conversationId}` してから保存する。`config` が無ければ保存だけである。
  - 投稿の `config` に `permissionMode` が無ければ `dontAsk` を足し、あればそのまま渡す。
  - PUT が通らなければ保存しない。PUT が通ったら、そのあいだに案内を止めても保存する。
  - server に既にある会話でも、確認せずに `config` で設定を上書きする。画面からの登録は、読み込んでいない既存の会話を上書きしない。ここが違う。
- `remove` は端末のリスナだけを消す。server の会話は消さない。該当する `key` のリスナが無ければ何も消えず、logcat に警告を残す。
- server へつなぐたびの `PUT /conversations/android:set-event` が 200・201 以外でも、受信は続ける。logcat に警告を残すだけで、`android:guide` の通知は止まらない。この会話が server に無ければ、リスナの操作は届かない。`android:guide` の PUT が通らなければ、従来どおり受信をやり直す。
- 受け取れるのは、下の「通知が届く期間」のあいだだけである。切断中の投稿は取り戻さない。
- server への通信に認証が無い。この会話に投稿できる者は、端末から定期的に送られるプロンプトを登録できる。
- `config` を付けずに、server に無い会話を指す `upsert` を送ると、「イベントリスナの会話」のとおり、入力を送った時点で app がそのリスナを消す。

server の URL は `local.properties` の `todaimori.serverUrl` で決まる。

## 通知するイベント

app は server の `GET /events` を受け続け、次のどちらかを満たすイベントだけを通知する。

- `type` が `message.posted` で、`conversation.id` が `android:guide` である
- `type` が `message.created` で、`conversation.id` が登録されたリスナのどれかの会話である

通知する文はイベントの `message.text` である。文の中の `{表示|よみ}` は画面には表示の側を出し、音声では読みの側を読む。

リスナの会話の `message.created` は、app が送った入力の応答に限らない。その会話のものはすべて通知する。

次のイベントは通知しない。

- 上の 2 つに当たらない会話のイベント
- `android:guide` の会話の、`message.posted` 以外のイベント
- リスナの会話の実行の失敗 (`failure`)。ログに残すだけである。

server との接続が切れているあいだに載った文は、つなぎ直しても通知しない。

## 利用者への届き方

1 つの文を、Notification と音声の 2 つで届ける。

- Notification は利用者が消すまで残る。残るのは新しい 20 件までである。音と振動は出さない。
- 音声は Bluetooth の出力 (A2DP または LE Audio) があるときだけ鳴らす。出力が無ければ読まずに捨て、後から読み直さない。有線のヘッドフォンと端末のスピーカーでは鳴らさない。

音声を捨てた場合も Notification は残る。

## 通知が届く期間

通知が届くのは、案内が有効で、app が server の受信を続けているあいだである。受信中は接続の状態を示す常駐の Notification が出る。

受信は次のときに始まる。

- 端末を起動したとき
- app を更新したとき
- A2DP の機器をつないだとき
- 画面で案内を有効にしたとき

LE Audio の機器をつないでも受信は始まらない。

受信は常駐の Notification の「停止」を押すか、画面で案内を無効にすると止まる。止めた後は画面で有効にするまで始まらない。A2DP の機器を外しても受信は止まらない。
