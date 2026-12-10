# 通知の仕組み

app が server の案内を利用者へ届けるまでの経路を、現状のコードに即してまとめる。記述は `30492dc` の時点のものである。

## 全体像

app が利用者へ届けるものは 2 つある。

- 案内: server から届いた文。Notification として出し、同時に音声で読み上げる。
- 前面通知: service が動いていることと、server との接続の状態を示す常駐の Notification。

どちらも `GuideService` が出す。案内の契機は server からのイベントだけで、端末の出来事 (Bluetooth の接続、時刻など) を契機に案内を出す経路は無い。

```mermaid
flowchart LR
  server[todaimori server] -- "GET /events (SSE)" --> service[GuideService]
  service -- 表示の文 --> notification[Notification]
  service -- 読みの文 --> speaker[Speaker]
  speaker -- 合成の依頼 --> voicevox[VOICEVOX server]
  speaker -- 再生 --> output[Bluetooth の出力]
  receiver[StartReceiver] -- 起動 --> service
  activity[MainActivity] -- 起動と停止 --> service
```

| クラス          | 役割                                                                              |
| --------------- | --------------------------------------------------------------------------------- |
| `GuideService`  | 前面 service。server のイベントを受け、Notification を出し、文を `Speaker` へ渡す |
| `Speaker`       | 文を VOICEVOX で音声にし、Bluetooth の出力があるときだけ 1 件ずつ鳴らす           |
| `Reading`       | 文の中の `{表示\|よみ}` を、表示の文と読みの文に展開する                          |
| `StartReceiver` | 端末の broadcast を受けて service を始める                                        |
| `MainActivity`  | 案内の有効と無効、権限、声の設定を扱う唯一の画面                                  |
| `Settings`      | 設定を SharedPreferences (`settings`) に保存する                                  |

app は coroutine も外部のライブラリも使わない。通信は `HttpURLConnection`、並行処理は素の `Thread`、JSON は `org.json` で書いている。

## service の起動と停止

service を始める契機は次の 4 つである。

- 端末の起動 (`BOOT_COMPLETED`)
- app の更新 (`MY_PACKAGE_REPLACED`)
- A2DP の接続 (`android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED` で、状態が `STATE_CONNECTED` のとき)
- 画面の操作 (スイッチを入れたとき、または案内が有効な状態で画面を新しく開いたとき)

前の 3 つは `StartReceiver` が受ける。`Settings.enabled` が偽なら何もしない。A2DP の切断では service を止めない。

service を止める契機は次の 2 つである。どちらも `Settings.enabled` を偽にするので、止めた後は `StartReceiver` が service を始めない。

- 前面通知の「停止」
- 画面のスイッチを切る

service は `START_STICKY` を返すので、system に止められた場合は system が始め直しを試みる。

### 起動を拒まれたとき

背景から前面 service を始めると、system が `ForegroundServiceStartNotAllowedException` で拒むことがある。`StartReceiver` のコメントは、app を電池の最適化の対象から外していない場合に起きるとしている。

拒まれたときは `GuideService.startRefused` を真にし、画面の server の行に「起動できなかった」と出す。Notification は出さず、始め直しもしない。次に起動が通ったときに `startRefused` は偽へ戻る。

## server からの受信

受信は `GuideService` の thread `todaimori-receiver` が行う。接続のたびに次の順で進む。

1. `PUT /conversations/android:guide` で会話を用意する。理由: 会話が無いと server の messages が 404 を返す。この会話で実行は起こさない。
2. `GET /events` を `Accept: text/event-stream` で開き、行を読み続ける。
3. `data:` で始まる行を JSON として読み、条件に合うイベントだけを案内として扱う。

案内として扱う条件は次の 2 つで、合わないイベントと JSON として読めない行はログも出さずに捨てる。イベントから使うのは `message.text` だけである。

- `type` が `message.posted` である
- `conversation.id` が `android:guide` である

接続が切れたときは 5 秒待って 1 から張り直す。間隔は固定で、回数の上限は無い。server は 15 秒ごとに keep-alive を送るので、45 秒のあいだ何も届かなければ切れたとみなす。

切断のあいだに server が出した文は取り戻さない。`Last-Event-ID` を送らず、イベントの id も見ていない。

接続先は build のときに決まる。server の URL は `local.properties` の `todaimori.serverUrl` から、会話の id は `app/build.gradle.kts` の固定値から `BuildConfig` へ入る。実行時に変える手段は無く、認証も行っていない。

## Notification

チャンネルは 2 つあり、どちらも重要度は `IMPORTANCE_LOW` である。Notification 自体は音も振動も出さず、音は `Speaker` が別に鳴らす。

| チャンネルの id  | 名前       | 用途     |
| ---------------- | ---------- | -------- |
| `guide`          | 案内の受信 | 前面通知 |
| `guide-messages` | 案内       | 案内     |

### 前面通知

id は 1 で固定である。題名に接続の状態を出し、「停止」の action を持つ。タップしても画面は開かない。

| 状態             | 題名                    | 画面の server の行 |
| ---------------- | ----------------------- | ------------------ |
| 接続を試みている | `todaimori: 接続中`     | 接続中             |
| 接続している     | `todaimori`             | 受信待ち           |
| 張り直しを待つ   | `todaimori: 再接続待ち` | 再接続待ち         |

### 案内の通知

案内 1 件につき Notification を 1 つ出し、group `guide-messages` にまとめる。本文は表示の文で、長い文は展開して読める (`BigTextStyle`)。タップしても何も起きず、利用者が消すまで残る。

- id は 100 から順に振る。service を始め直したときは、残っている案内の id の次から振る。
- 残す件数は 20 件までで、超える分は古いものから消す。
- group の summary は id 2 で固定である。

案内の通知は読み上げより先に出す。読み上げを捨てた場合も通知は残る。

## 読み上げ

server の文は `{表示|よみ}` の記法を含むことがある。`Reading` が、通知には表示の側を、読み上げには読みの側を渡す。形が合わない部分はそのまま残す。

`Speaker` は文を上限の無いキューに積み、thread `todaimori-speaker` が 1 件ずつ順に処理する。読み上げの最中に次の文が届いても割り込まず、前の再生が終わるまで待たせる。同じ文が 2 回届けば 2 回読む。

1 件の処理は次の順で進む。

1. Bluetooth の出力が無ければ、文を捨てる。
2. VOICEVOX server の `/audio_query` と `/synthesis` で WAV を得る。話者、音量、速度、ピッチ、抑揚は `Settings` の値を使う。
3. Bluetooth の出力をもう一度確かめ、無ければ捨てる。理由: 合成の最中に Bluetooth が切れたとき、端末のスピーカーから鳴らさない。
4. audio focus を `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` で求め、取れなければ捨てる。
5. `MediaPlayer` で鳴らす。usage は `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` である。

Bluetooth の出力があるとみなすのは、出力の機器に `TYPE_BLUETOOTH_A2DP`、`TYPE_BLE_HEADSET`、`TYPE_BLE_SPEAKER` のいずれかがあるときである。有線のヘッドフォンと端末のスピーカーは含まない。

捨てた文と、合成や再生に失敗した文は、ログに残すだけで読み直さない。画面にも通知にも出さない。

## 権限と設定

| 権限                 | 用途                             | 無いとき                           |
| -------------------- | -------------------------------- | ---------------------------------- |
| `POST_NOTIFICATIONS` | Notification を出す              | 画面に警告を出す。service は続ける |
| `BLUETOOTH_CONNECT`  | A2DP の接続の broadcast が求める | 画面に警告を出す。service は続ける |

`BLUETOOTH_CONNECT` をコードが直接使う箇所は無い。[`BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED`](https://developer.android.com/reference/android/bluetooth/BluetoothA2dp#ACTION_CONNECTION_STATE_CHANGED) が、target SDK が 31 以上の app にこの権限を求めている。

画面を開くたびに `POST_NOTIFICATIONS` と `BLUETOOTH_CONNECT` を求める。権限が無い場合の分岐は service の側に無い。

電池の最適化は画面のボタンから system の設定 (`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) へ送って外してもらう。外していない場合の扱いは「起動を拒まれたとき」に書いた。

`Settings` が持つ値は `enabled` と声の設定だけである。`enabled` は案内の有効と無効で、既定は有効である。声の設定は話者、音量、速度、ピッチ、抑揚の 5 つである。Notification の出し方を変える設定は無い。

## #6 に関わる現状の制約

[#6](https://github.com/ansanloms/todaimori-android-client/issues/6) は端末の出来事を server へ送って案内を鳴らすことを求めている。現状のコードは次の点でそれを満たしていない。

- server へ送るのは、会話を用意する `PUT` だけである。出来事を載せて送る経路は無い。
- 受けるのは会話 `android:guide` の `message.posted` だけである。実行の応答 (`message.created`) は捨てている。
- 出来事を表す型が無い。A2DP の接続は `StartReceiver` の中の分岐で、service を始めることにしか使っていない。
- service を始める契機と、出力の判定とで、対象の機器が食い違う。契機は A2DP の接続だけだが、出力の判定は LE Audio の機器も Bluetooth の出力とみなす。LE Audio の機器をつないでも service は始まらない。
- 時刻を契機にする仕組み (alarm など) が無い。
- 読み上げは Bluetooth の出力が無いと文を捨てる。有線のヘッドフォンは対象に入らない。
- 切断のあいだの文を取り戻さない。出来事を送る経路を足しても、送った直後に接続が切れれば応答の案内は届かない。
- テストが無い。CI が走らせるのは `assembleDebug` と `lint` だけである。
