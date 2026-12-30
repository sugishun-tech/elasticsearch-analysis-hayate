# Hayate と Kuromoji の学習量・辞書規模別の比較

[全条件の表](results/REPORT.md) ・ [シード別の値](results/trials.tsv) ・ [差と範囲](results/summary.tsv) ・ [検索順位の差](results/ranking.tsv) ・ [分割と調整記録](results/experiment.json) ・ [前回の配布版・再学習比較](../README.md)

公開2コーパス × 訓練量6段階 × 辞書6規模 × 5シードの360組で、同じ入力から2種類のモデルを作った。1組につき各エンジンの分割、検索用フィルター通過後の出力、解析速度、検索順位を測定した。2026年12月30日の結果。

## 結果の読み方

訓練量100%・70万見出しの5シードを示す。F1 は百分率の平均、速度は検索用フィルターを通した実時間ベースの中央値。モデル容量は非圧縮の合計。

| コーパス | 解析器 | 分割 F1 | search F1 | 辞書外 search F1 | MB/s | モデル MiB |
|---|---|---:|---:|---:|---:|---:|
| KWDLC | Hayate | 97.29 | 82.31 | 64.77 | 4.29 | 44.94 |
| KWDLC | Kuromoji | 96.30 | 81.25 | 52.81 | 2.34 | 11.15 |
| UD Japanese GSD | Hayate | 96.92 | 90.02 | 74.84 | 4.05 | 44.62 |
| UD Japanese GSD | Kuromoji | 94.27 | 86.22 | 69.03 | 2.73 | 10.94 |

- **分割と原形化**。訓練量・辞書規模・コーパスを組み合わせた72条件のうち、5シード平均の search F1 は71条件で Hayate が高く、うち66条件では5回すべてで高かった。逆転した KWDLC・1%・70万見出しでは Hayate 76.26%、Kuromoji 76.37%。分割 F1 では KWDLC の1%または5%で辞書が大きい5条件で Kuromoji が高かった。
- **辞書外**。1万見出しでの search 正解の辞書外率は KWDLC 76.1%、GSD 70.0%。70万では3.2%、7.2%に下がる。訓練量100%で Hayate の search F1 の優位幅は、1万の41.54、42.21ポイントから、70万の1.06、3.80ポイントまで縮んだ。小辞書の大差だけを配布モデルに当てはめるのは危険だ。
- **速度と容量**。実時間で Hayate が速かったのは72条件のうち58条件。5シードすべてで速かったのは23条件。例えば上表の GSD では1回逆転した。モデルファイルは全360組で Kuromoji が小さかった。辞書規模と担当 CPU に偏りがあるため、表を縦に比較して辞書を増やすと速くなると結論しない。同一 CPU に固定して別 JVM で再測定した6条件中、Hayate が速かったのは5条件。GSD の1万見出しでは Kuromoji が速かった。70万見出しのピーク RSS は KWDLC で Hayate 201.56 MiB、Kuromoji 125.04 MiB、GSD で205.02 MiB、122.23 MiB。全条件と追加測定の絶対速度には差があり、実運用で同じ倍率を見込めるとは限らない。
- **検索**。32問の平均 nDCG@10 は54条件で Kuromoji が高かった。70万・100%の両コーパスでは、全シードで Kuromoji が高くても、質問を抽出し直した差の区間はどちらも0を含む。語の区間・原形を当てる精度から、適合文書を上位に出せるかは判断できない。

**JQaRA 全1,667問での確認**では、上表と同じ訓練量と辞書規模でシード317に固定した。nDCG@10 は KWDLC で Hayate 0.50422、Kuromoji 0.50353、GSD で0.50263、0.50579。丸め前の差（Hayate − Kuromoji）の質問単位の95%区間は順に [−0.00370, +0.00513] と [−0.00888, +0.00241] だった。順位の優劣を一方に決める根拠は弱い。これは同等性の証明でもない。32問の測定からは質問数と BM25 の文書統計が両方変わる。

## 比較の対象

- Hayate は elasticsearch-analysis-hayate 0.2.0（a8df758）、Kuromoji は公式 analysis-kuromoji 9.6.0 の Lucene 10.5.2。辞書と学習済みパラメータを両者とも入れ替えた。公式 Kuromoji の解析器とフィルターに、ここで実装したコスト推定器を組み合わせている。既製品を導入する際の判断には前回の配布版比較も参照してほしい。
- 両者に同じ学習文、語境界、形態素属性、外部辞書を渡した。デコーダー、素性、未知語処理、品詞変換、モデルの表現能力は異なる。特に小辞書では、辞書にない単語の境界も文字列から直接学べる Hayate と、未知語候補の作成が字種規則に依存する Kuromoji で、与えられた情報の活用法が異なる。
- [build.py](build.py) は作業先に限って Hayate のモデル読み込み部分を差し替える。Java の推論コードはリポジトリのソースからコンパイルする。[Sweep.java](Sweep.java) は Lucene の Analyzer 上に両方の処理列を組み立てる。Kuromoji の使用は比較ツール内に限定した。前回の GSD 再学習モデルで、両者の raw と search の全 test 出力をプラグイン経由の結果と照合した。

## 分割と学習

[前回の前処理](../prepare.py) を共用する。KWDLC の id/split_for_pas と UD Japanese GSD r2.19 の train・dev・test を固定した。train 内の重複は残し、dev、test の順に先行分割と同じ本文および分割内の重複を除いた。訓練量を変える前に一度だけ行う。類似文や辞書の出典との重複までは除けない。

| コーパス | train 1% | 5% | 10% | 25% | 50% | 100% | dev | test |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| KWDLC | 123 | 614 | 1,227 | 3,068 | 6,136 | 12,271 | 1,574 | 2,168 |
| UD Japanese GSD | 71 | 353 | 705 | 1,763 | 3,525 | 7,050 | 507 | 543 |

単位は文。シード317〜321でそれぞれ文番号を並べ替え、先頭から四捨五入した文数を使用する。各シード内では小さい標本が大きい標本に含まれる。100% では全シードで文集合が等しく、順序と Hayate の学習乱数が異なる。Kuromoji の頻度計算は決定的で、同率候補の順序などを除けば同じ推定になる。5つの独立したテスト集合とは解釈できない。

[inputs.py](inputs.py) で [MeCab 用 JUMAN 辞書 7.0](https://distfiles.macports.org/mecab/mecab-jumandic-7.0-20130310.tar.gz) と [Hayate 0.5.0 同梱の IPADIC](https://github.com/sugishun-tech/hayate/tree/af1e50c1064272171cc37998bf6f328e123002e5/vendor/ipadic) を統合した。配布時の接続 ID と単語コストをゼロにし、品詞・活用・原形・読みを残す。BMP 内の表層1〜8文字、原形1〜15文字、読み1〜63文字に制限し、空白・区切り記号等を含む行を除く。同一表層から出典優先度と UTF-8 辞書順で1行を選ぶ。

出典は JUMAN の一般ファイル、ContentW、Auto・Wikipedia、IPADIC の順に優先し、同順位なら短い表層を優先、同じ長さなら表層の SHA-256 順。先頭1万・2万・5万・10万・30万・70万表層を取り、各辞書内で表層順に整列した。70万では JUMAN 637,163 語と IPADIC 62,837 語。規模とともに語長・語種・出典の構成も変わる。train 由来の前回の辞書は使わず、train の語を追加して辞書を膨らませる処理も行わない。

両者ともコーパスごとに、1万見出し・train 100%・シード317で2候補を学習し、dev 分割 F1 が最大のものを全条件に固定した。同点なら先頭を選ぶ。調整回数を揃えたが学習時間や最適化の難しさは異なる。低い訓練割合にも全量で選んだ設定を適用するため、少数のラベルしか入手できない場合の性能とは区別する。test と検索の適合判定は調整に使わない。

| 手法 | dev の候補 | KWDLC 採用 | GSD 採用 |
|---|---|---:|---:|
| Hayate 境界学習の cost | 0.018 / 0.18 | 0.018 | 0.18 |
| Kuromoji 加算平滑化の α | 0.1 / 1.0 | 0.1 | 0.1 |

- [trainh.py](trainh.py) は C 版 Hayate の境界学習を1エポック行い、量子化モデルとタグ決定木（深さ16、gain 0.9）を作る。合成数字の追加を無効化した。10万語以上は [fasttags.py](fasttags.py) で未観測語の書き出しをまとめた。通常版とのバイト一致を1万・2万・5万・70万の標本で検査した。
- [ktrain.py](ktrain.py) は品詞・活用状態間の二連接と状態別の単語出現を数える。状態遷移と語の確率を加算平滑化し、負の自然対数の1,000倍を丸めて格納する。未知語にも平滑化した枠を確保する。辞書内の既出語には train で観測した語義を割り当てる。未観測の見出しは外部辞書の属性を保持する。Lucene の辞書ビルダーで全6規模の見出しを読み戻して確認した。公式 IPADIC の学習過程を再現したという主張はしない。

## 採点

- **raw** は句読点を捨てる検索モードのトークナイザーで複合語の併記を無効にし、文中の UTF-16 開始・終了位置の完全一致を数える。
- **search** は反復記号展開、同じ設定の分割、原形化、品詞除去、ja_stop、数値変換、カタカナ長音処理、lowercase の順。正解は各コーパスで定義した内容語の区間と原形。正解・予測の双方に NFKC、小文字化、対象のカタカナ長音除去を適用する。機能語が残れば誤検出になる。数値をまとめた場合など、フィルターが意図どおり動いてもコーパスと一致しないことがある。
- [共通採点器](../../accuracy.py) が空白・句読点・記号だけの区間を除外し、同じ文内の同じキーを一度だけ数える。全 test 文の一致数を TP、予測数を P、正解数を G とし、マイクロ F1 を 2TP/(P+G) とする。**辞書外**は原文区間の表層が共通辞書にない正解と予測に絞って同じ式で計算する。train 未出語とは異なり、辞書規模ごとに母集団も変わる。
- **nDCG@10** は [JQaRA](../../results/retrieval.json) の質問 ID を SHA-256 順に並べた先頭32問。全条件で同じ判定済み候補100件ずつ、和集合3,198文書で [Lucene の BM25](Rank.java)（k1=1.2、b=0.75）を構築した。質問と本文の両方に search を適用し、OR で検索する。適合は二値、非ヒットは0点、同点は文書 ID のハッシュ順。各問の上位10件の割引利得を理想順位で正規化し、32問を等重みで平均した。候補内の順位を調べる小標本で、全文書を対象とする検索性能や、前回の全1,667問と直接は比較できない。
- [ranking.tsv](results/ranking.tsv) は各質問について Hayate − Kuromoji をシード平均してから、質問を対応付きで復元抽出した2,000回の平均差の中央95%区間（乱数20261230）。同じ質問を使った5回を独立とは数えない。訓練量100%・70万見出し・シード317の2組では、同じモデルで全1,667問・144,372文書でも再測定した。こちらの区間も質問単位で同じ方法を使う。多重比較の補正はしていない。1条件だけを選び有意差を主張する用途には向かない。

## 速度とメモリ

1組は同じ論理 CPU に固定した単一 JVM、解析スレッド1本で実行した。各組の実行順はコーパス・辞書規模・訓練割合・シードの添字の和の偶奇で入れ替えた。事前に保持した test 全文を search に通し、出力語・オフセット・位置増分・位置長のハッシュとトークン数を照合する。起動、モデル読み込み、ファイル入出力、採点、索引作成、HTTP 通信を速度に含めない。

1. **全360組**では正解照合用出力とチェック用の1周を経て、全文を1周ずつ3回測定した。改行を除いた UTF-8 バイト数を各中央値で割る（1 MB は100万バイト）。実時間と解析スレッド CPU 時間、ThreadMXBean によるスレッドのヒープ割当量を保存した。CPU 時間に他スレッドの JIT、GC 等は含まれない。モデル容量は Hayate の2ファイル、Kuromoji の8ファイルの非圧縮サイズで、共通コード・文字種表等を除く。
2. **別 JVM での確認**は train 100%・シード317・1万/10万/70万の計6組。モデル構成ファイルの SHA-256 の連結に対する SHA-256 と出力ハッシュ・件数が全条件測定と一致することを必須とした。全組を同一 CPU 上で逐次処理し、各エンジンだけを入れた新規 JVM を順序を逆にして2回起動した。1標本は test を丸ごと繰り返して512 KiB 以上とし、チェック1周、ウォームアップ3標本、計測5標本。Linux の /proc/self/status の VmHWM を計測直後に読む。ピーク RSS は JVM、クラス、ヒープを含むプロセス全体の値で、モデルのみの常駐量とは異なる。

共有仮想マシンで他の処理も並走しており、特に短い実時間測定は負荷と JIT に左右される。全条件では複数の組で JVM を再利用した。初回はタグ表の一部を先に作り、複数 CPU に分担した。メモリ不足で停止したワーカーは並列度を下げて未完了の組からやり直した。計測済みの組を速度で除外していない。CPU・実行順と各回の値は [pairs.jsonl](results/pairs.jsonl)、別 JVM の標本は [isolated.json](results/isolated.json) にある。速度差が小さい場合は専有できる環境での再測定を勧める。

## 再現

Linux x86_64、Python 3.12、C17 コンパイラ、tar、taskset を使用。Elasticsearch 9.6.0 配布物の JDK をコンパイルと実行の両方に使う。実測時は OpenJDK 27.0.1.1 で、Lucene が Vector API の利用に関する警告を出した。両モデルで同じ設定を使った。ノードの起動は不要。初回に公開コーパス、辞書、Hayate の学習コード、Elastic 配布物を取得し、固定したダイジェストと照合する。リポジトリのルートで実行する。

```sh
F=benchmarks/analysis/matched/factorial
WORK="$PWD/build/factorial"
python3 -m venv build/factorial-venv
. build/factorial-venv/bin/activate
python -m pip install -r benchmarks/analysis/requirements.txt
export OPENBLAS_NUM_THREADS=1
python -B "$F/run_grid.py" all --work "$WORK"
```

- 既定は利用可能な先頭 CPU で逐次実行する。余裕があれば `--cpus 2,3` 等を指定できる。並列数に応じてモデル構築・JVM のメモリ消費も増える。結果は `$WORK/results` 以下。実行時間とメモリの値は環境依存。
- 分けて動かすには `prepare --retrieval`、`measure` の順。いずれも `--work "$WORK"` を渡す。完了済みペアを保持する再開は `measure --resume`。同一のコード、学習入力、配布物、質問数を使う。`isolate` は測定済み作業先の別 JVM 確認と集計、`report` は再集計のみ行う。
- `--cache DIR` でダウンロード先、`--hayate DIR` でローカルの Hayate 0.5.0、`--es-home DIR` で展開済みの Elasticsearch 9.6.0 を指定できる。ローカルの指定時は同じ版を用意する。キャッシュの既定は `build/bench-cache`。
- `--queries 1667` は全質問への拡張用。新しい作業先を使う。128問を超えるとヒープ上限を1ワーカーあたり2 GiB に増やす。既定では360組で32問ずつ測定後、最大辞書・全訓練量の2組で全問を測る。後者だけを再実行するには `full-search` を指定する。

同梱データの検証と再集計だけなら Python 標準ライブラリで足りる。テストは全条件の網羅、重複や欠落、入力の対応、F1 の再計算、表のバイト一致を検査する。

```sh
python3 -B benchmarks/analysis/matched/factorial/test_grid.py
python3 -B benchmarks/analysis/matched/factorial/report_grid.py
```

## 京都大学テキストコーパスの追加手順

公開注釈の ID だけを照合した。毎日新聞1995年版 CD-ROM の原文が手元にないため、本文を要する学習、評価、速度測定は未実施。[公式の復元手順](https://github.com/ku-nlp/KyotoCorpus/tree/a8946d6f5c1d659d00af9e35b58f2e58572346a9) に従い、利用可能な CD-ROM と Perl 等を用意する。

```sh
git clone https://github.com/ku-nlp/KyotoCorpus.git build/KyotoCorpus
git -C build/KyotoCorpus checkout a8946d6f5c1d659d00af9e35b58f2e58572346a9
python -B benchmarks/analysis/matched/kyoto.py build/KyotoCorpus --audit-only
(cd build/KyotoCorpus && ./auto_conv -d /mnt/cdrom)
python -B benchmarks/analysis/matched/factorial/run_grid.py all \
  --work "$PWD/build/factorial-three" --kyoto "$PWD/build/KyotoCorpus"
```

復元済みなら最後のコマンドに dat/syn/*.knp を含むルートを渡す。[kyoto.py](../kyoto.py) は構文解析用 id/train.id から id/full/dev.id を取り分け、id/test.id を固定する。重複文除去前で train 35,478、dev 1,145、test 1,783 文。分割 ID と38,406文の ID 集合をハッシュで検査し、公開2コーパスと合わせて540組を実行する。公開 ID のみの検査は3行目までで完了する。

コーパス本文、検索文書、辞書、学習済みモデルは含めていない。[KWDLC](https://github.com/ku-nlp/KWDLC)、[UD Japanese GSD](https://github.com/UniversalDependencies/UD_Japanese-GSD)、[JQaRA](https://huggingface.co/datasets/hotchpotch/JQaRA)（Yuichi Tateno、JAQKET、日本語版 Wikipedia の各執筆者）および各辞書の配布条件は取得元を参照。
