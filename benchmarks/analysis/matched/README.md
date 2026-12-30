# 同じ学習データ・基礎辞書で比較する Hayate と Kuromoji

[全構成の結果](results/REPORT.md) ・ [計測環境とハッシュ](results/environment.json) ・ [前回のベンチマーク](../README.md)

Elasticsearch 9.6.0 上で KWDLC と UD Japanese GSD を別々に評価した。各 test で次の2通りを測った。

- **配布版（release）** は analysis-hayate 0.2.0 の通常ビルドと公式 analysis-kuromoji 9.6.0。元のモデル、辞書、フィルターを使用する。Hayate は既に KWDLC の訓練部分を利用しており、元の学習条件は異なる。
- **共通辞書・再学習（refit）** は各コーパス内で train、dev、test、辞書入力を固定した。両者とも配布版の語彙・学習済みコストを外し、各エンジン用のモデルを train から再構築した。解析器とフィルターは配布版のものを使う。Kuromoji のコスト推定器は今回実装した。公式 IPADIC の学習法の再現や、エンジン単体の優劣の判定には使えない。

学習量・辞書規模・乱数を変えた[追加実験](factorial/README.md)では、訓練量から独立した外部辞書を両者に渡し、検索順位も測定した。

## 今回の結果

2026年12月30日の計測。共通の検索フィルター列（search）を通した後の test 値を抜粋した。各組は Hayate / Kuromoji の順で示す。

| 条件 | コーパス | 速度 MB/s | 内容語 F1（%） | F1 差と95%区間（ポイント） |
|---|---|---:|---:|---:|
| 配布版 | KWDLC | 3.81 / 1.79 | 83.29 / 71.87 | +11.42［+10.73, +12.13］ |
| 配布版 | GSD | 3.38 / 2.02 | 68.76 / 75.44 | −6.68［−7.73, −5.60］ |
| 再学習 | KWDLC | 4.07 / 4.42 | 75.42 / 73.42 | +2.00［+1.55, +2.48］ |
| 再学習 | GSD | 3.12 / 3.00 | 84.19 / 80.59 | +3.60［+2.90, +4.30］ |

共通辞書で再学習すると、KWDLC では Hayate の F1 が下がり、Kuromoji の F1 が上がった。GSD では両者とも F1 が上がり、順位が逆転した。再学習で精度が一律に上がるとは言えない。再学習後の search で辞書外の内容語を区間・原形ともに正しく出せた割合は KWDLC で27.50% / 23.38%、GSD で27.05% / 23.39%にとどまった。

配布版の search では、両コーパスとも4回すべての JVM 起動で Hayate の処理量が多かった。再学習後は KWDLC で4回中3回 Kuromoji、GSD で4回中3回 Hayate が上回った。特に KWDLC の Kuromoji は4回目だけ1.31 MB/s、他の3回は4.41〜4.45 MB/s だった。全標本を含めた。速度差が小さい条件の順位は実行環境によって入れ替わり得る。

## 再現方法

リポジトリのルートから実行する。Linux x86_64、Python 3.12、JDK 21（PATH 上の java と javac）、C17 コンパイラ、tar、taskset を使用。Elasticsearch ノードの起動やプラグインのインストールは不要。初回は Maven、Elastic、GitHub から依存ファイルを取得し、ハッシュを検証する。

```sh
python3 -m venv build/matched-venv
. build/matched-venv/bin/activate
python -m pip install -r benchmarks/analysis/requirements.txt
python -B benchmarks/analysis/matched/benchmark.py
```

作業先は実行ごとに新規の `build/matched-*/`。先頭に作業先、最後に `results/REPORT.md` の場所を表示する。配布版のテスト、データ準備、再学習、辞書照合、速度測定、dev・test の採点、集計を順に行う。再学習した ZIP はベンチマーク専用で、配布には使わない。通常の Hayate プラグインに Kuromoji は追加されない。

- `--cpus 2,3` で KWDLC と GSD の論理 CPU を指定する。既定は利用可能な先頭2個。1個だけ指定した場合は逐次実行。
- `--es-home /path/to/elasticsearch-9.6.0` で手元の配布版の lib と jdk を指定できる。既存の設定、プラグイン、インデックスには触れない。
- `--cache DIR` で既定の `build/bench-cache` を変更できる。取得済みなら `--offline` が使える。ビルドの依存 JAR は常に `build/deps` に置く。`--prepare-only` は再学習と照合までで止まる。

同梱の数値だけで集計を検証するには、上の Python 環境で次を実行する。1行目は一時ディレクトリで再計算した TSV と Markdown のバイト一致などを検査する。2行目は指定先の集計表を再生成する。

```sh
python -B benchmarks/analysis/matched/test_matched.py
python -B benchmarks/analysis/matched/report.py benchmarks/analysis/matched/results
```

## 分割と辞書

| コーパス | train 文 | dev 文 | test 文 | test 文書 | 見出し | 語義・属性別の行 |
|---|---:|---:|---:|---:|---:|---:|
| [KWDLC](results/kwdlc/split.json) | 12,271 | 1,574 | 2,168 | 698 | 19,253 | 21,168 |
| [UD Japanese GSD](results/gsd/split.json) | 7,050 | 507 | 543 | 543 | 20,089 | 22,392 |

[prepare.py](prepare.py) は [KWDLC の指定版](https://github.com/ku-nlp/KWDLC/tree/c6ae49d29eca4e1134c6676d682adf5ed6a25f5a) の id/split_for_pas と [UD Japanese GSD r2.19](https://github.com/UniversalDependencies/UD_Japanese-GSD/tree/33e7310b58308e85fd2b33a2fc3ef3e434f821c7) の公式分割を使う。train 内の重複は頻度として残す。dev、test の順に先行分割と同じ本文と分割内の重複を除く。KWDLC は dev から7文と4文、test から20文と7文を除外。GSD は除外なし。完全一致での検査なので類似した文は残り得る。両 test の本文と正解は前回の SHA-256 と照合した。

各コーパスで train だけを集計し、表層・品詞・細分類・活用型・活用形・原形・読み・頻度を持つ1個の `lexicon.jsonl` を両学習器に渡す。同一表層内は頻度降順、同数なら属性順。外部辞書、ユーザー辞書、dev・test の語彙は加えない。KWDLC の未定義語は名詞扱い。GSD は UPOS と XPOS を JUMAN 系に近似変換し、原形に LEMMA、学習時の読みに UnidicInfo の発音を使う。読みの正解には使わない。

両形式に収まるように表層は1〜8文字、原形は15文字以内、読みは63文字以内とし、補助平面の文字、空白入りの表層や CSV 区切り記号等を除く。辞書から外れた延べ語数は KWDLC で98、GSD で1,209（長さ99、区切り記号等1,110）。学習文と評価対象には残す。両入力のハッシュと、コンパイル後の全見出しを照合した。

## 学習条件

各コーパスで同じ設定を使った。dev は診断・採点専用で、パラメーターやチェックポイントの選択には使わない。双方の学習器は test を読まない。

- [Hayate](fit_h.py) は [0.5.0 の学習コード](https://github.com/sugishun-tech/hayate/tree/af1e50c1064272171cc37998bf6f328e123002e5) で境界モデル（cost 0.18、seed 317、20 epoch、Q8）と文脈決定木（深さ16、gain 0.9）を学習する。境界学習は文内の表層を空白なしで連結し、辞書の多義語には先頭の粗い品詞を使う。辞書外の合成数字を削除し、タグの語彙を全件検証する。作業用 ZIP の2モデルと、サイズ・ハッシュを検証する Engine の定数を更新する。fit-h.json の epoch 別 dev 値は境界だけの診断値。
- [Kuromoji](fit_k.py) は公式 Lucene 10.5.2 の Viterbi とフィルターを使う。品詞を IPADIC 系へ写し、品詞・活用型・活用形の状態間の遷移、および状態内の各辞書行の出現頻度を推定する。加算平滑化 0.1、コストは自然対数による負の対数確率の1,000倍を丸めた値。文頭・文末は ID 0。未知語用に状態ごとに未観測1枠を設け、文字種から状態への対応を固定する。公式 DictionaryBuilder で語彙・未知語・接続コストの8ファイルを置換し、文字種定義とクラスファイルは保持。[KuroCheck.java](KuroCheck.java) で辞書の全行と接続行列を読み戻す。
- 辞書の入力が共通でも、語義の選択、品詞変換、未知語処理、複合語処理、除外語は実装に依存する。配布版からの差には辞書サイズと学習法の変化が両方含まれる。

## フィルターと指標

[前回の設定](../AnalysisBench.java) を再利用する。X は hayate または kuromoji。共通の X_tokenizer は mode=search、discard_punctuation=true、discard_compound_token=true。

| 構成 | 処理 | 正解 |
|---|---|---|
| raw | X_tokenizer | 語の区間 |
| base | X_tokenizer → X_baseform | 区間と原形 |
| reading | X_tokenizer → X_readingform | 区間とカタカナ読み。KWDLC の読みがある範囲のみ |
| standard | 各プラグインの標準アナライザー X | 内容語の区間と正規化原形 |
| search | X_iteration_mark → X_tokenizer → X_baseform → X_part_of_speech → ja_stop → X_number → X_stemmer → lowercase | standard と同じ |
| completion | X_completion の index モード | 補完候補の正解がないため速度のみ |

[前回の採点器](../accuracy.py) で UTF-16 の開始・終了位置を原文と照合する。空白・句読点・記号だけの区間を除き、文内の完全一致集合で TP を数える。内容語は KWDLC では名詞・動詞・形容詞・副詞、GSD では NOUN・PROPN・NUM・VERB・ADJ・ADV。両側に NFKC、小文字化、一定長以上のカタカナ末尾の長音除去を適用する。残った機能語は誤検出に数える。正解の分割規約・正規化とフィルターの働きの両方を反映する指標で、検索順位やトークングラフの互換性は測れない。

[文書単位の件数](results/counts.tsv) を合算し、micro F1 = 2 × TP /（予測数 + 正解数）を求める。配布版の test では全18条件の3件数を前回と照合する。辞書外は正解区間の表層が共通辞書にない語。配布版の辞書外集計にも同じ基準を使う。test の F1 差は文書ごとに両者の出力をペアにし、同じ文書数を復元抽出して毎回 F1 を計算し直す。10,000回の2.5・97.5パーセンタイルを表示（NumPy PCG64、seed 20261230）。学習のばらつきは含まず、多重比較の補正もしていない。

[速度の全標本](results/times.tsv) は2条件 × 2コーパス × 2エンジン × 6構成 × 4 JVM × 5回の960件。Elasticsearch の解析レジストリに片方だけを読み込み、単一スレッドで test の全文を1標本あたり UTF-8 で262,144バイト以上になるまで反復する。入力改行を除き、実時間で割った十進 MB/s を示す。起動・辞書読込・ファイル入出力・HTTP・索引作成は含まない。全トークンと位置情報のハッシュ計算は含む。

測定時はコーパス別に CPU 2 と 3 へ固定して並走し、JVM の起動回ごとに両者の順を交替した。毎回、出力の参照値を取り、構成順を共通の乱数で並べ替えながら予熱3回、本測定5回を行う。各 JVM 内の中央値を求め、4個の中央値を代表値にした。独立した計測のため、前回の値と直接引き算すると実行環境や手順の差が混ざる。

原文・正解データ・辞書・モデル・外部 ZIP は同梱しない。[KWDLC の利用案内](https://github.com/ku-nlp/KWDLC/blob/c6ae49d29eca4e1134c6676d682adf5ed6a25f5a/README.md) と [UD Japanese GSD contributors の配布条件](https://github.com/UniversalDependencies/UD_Japanese-GSD/blob/33e7310b58308e85fd2b33a2fc3ef3e434f821c7/README.md)（[CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/)）を参照。
