# 通知の仕組み

app がどの会話の、どのイベントを利用者へ通知するかをまとめる。記述は `30492dc` の時点のものである。

## 通知に使う会話

app が通知するのは、id が `android:guide` の会話 1 つだけである。

- id は `app/build.gradle.kts` に書いた固定値で、実行時に変える手段は無い。
- 会話は app が用意する。server へつなぐたびに `PUT /conversations/android:guide` を送る。
- app はこの会話へ入力も文も送らない。会話に文を載せるのは app の外である。[#6](https://github.com/ansanloms/todaimori-android-client/issues/6) によると、旅行の決行中の案内は別の client が回す定期実行から届いている。
- この会話で実行は起きない。会話を作るときに `model` と `effort` を渡しているが、使われない。

server の URL は `local.properties` の `todaimori.serverUrl` で決まる。

## 通知するイベント

app は server の `GET /events` を受け続け、次の 2 つを満たすイベントだけを通知する。

- `type` が `message.posted` である
- `conversation.id` が `android:guide` である

通知する文はイベントの `message.text` である。文の中の `{表示|よみ}` は画面には表示の側を出し、音声では読みの側を読む。

次のイベントは通知しない。

- ほかの会話のイベント
- `android:guide` の会話の、`message.posted` 以外のイベント。実行の応答 (`message.created`) もここに入る。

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
