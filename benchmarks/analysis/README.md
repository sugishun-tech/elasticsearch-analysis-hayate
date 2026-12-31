# Hayate 0.2.0 と公式 Kuromoji の解析・検索ベンチマーク

[集計表](results/REPORT.md) ・ [計測環境とハッシュ](results/environment.json) ・ [再現手順](#再現手順)

2026年12月30日、Elasticsearch 9.6.0 で [analysis-hayate 0.2.0](https://github.com/sugishun-tech/elasticsearch-analysis-hayate/commit/079fdda683f4fdce6038e66b651f9f8060eb2ab3) の単独版と [公式 analysis-kuromoji 9.6.0](https://www.elastic.co/docs/reference/elasticsearch/plugins/analysis-kuromoji) を測定した。比較用の公式 ZIP はベンチマーク専用。各 JVM は片方のプラグインだけを読み込む。通常のビルド、テスト、配布物には追加の依存が生じない。

[同じ train・dev・test と基礎辞書での再学習比較](matched/README.md)を追加した。配布版も同じ計測手順で再測定した。[結果表](matched/results/REPORT.md)に両条件を併記している。

[訓練量と辞書規模を変えた360組の追加実験](matched/factorial/README.md)では、検索フィルター後の F1、辞書外 F1、速度、メモリ、JQaRA の nDCG@10 を比較した。

## 結果の読み方

この計測では「速度」を入力あたりの解析処理量、「精度」を検索順位・語の区間と原形・固定例への一致に分けた。旧版 0.0.1 の計測とは句読点処理、コーパスの重複除外、アナライザーの構成が異なる。旧版からの速度変化を求める場合は旧版も同じ条件で測る必要がある。

### 解析速度

入力の UTF-8 バイト数を実時間で割った値。1 MB は 1,000,000 バイト。各セルは Hayate / Kuromoji の順で示す。

| 入力 | 件数 | 標準 MB/s | 標準の倍率 | 共通検索 MB/s | 共通検索の倍率 |
|---|---:|---:|---:|---:|---:|
| KWDLC | 2,168 | 5.07 / 3.14 | 1.62倍 | 4.77 / 2.55 | 1.87倍 |
| UD Japanese GSD | 543 | 4.78 / 3.21 | 1.49倍 | 4.31 / 2.73 | 1.58倍 |
| 求人原稿 | 24 | 6.79 / 4.21 | 1.61倍 | 5.92 / 3.02 | 1.96倍 |
| 検索語 | 64 | 6.66 / 4.95 | 1.35倍 | 5.09 / 3.12 | 1.64倍 |

標準設定で検索語1件あたりの解析時間は平均約3.40 µs / 4.56 µs。4種類の入力と各設定を組み合わせた21条件で、同じ起動番号の JVM の中央値を比較した全84組で Hayate の処理量が多かった。最も差が小さい条件は検索語の補完 query で1.18倍。補完では出力する候補数も異なり、同じ検索語64件に対し560 / 635トークンだった。小さい固定集合の繰り返しではキャッシュが効く。求人原稿や検索語の値を本番の負荷やクラスタの応答時間に換算することはできない。

### 検索順位

JQaRA test の全1,667問について、各100件の候補を BM25 で並べ替えた。nDCG@10 は正解を上位に多く置くほど高くなる。差は Hayate − Kuromoji。

| 設定 | Hayate | Kuromoji | 差 | 差の95%区間 |
|---|---:|---:|---:|---:|
| 標準 | 0.5055 | 0.5042 | +0.0013 | [−0.0042, +0.0068] |
| 共通検索 | 0.5060 | 0.5039 | +0.0021 | [−0.0033, +0.0076] |
| 分割のみ | 0.5067 | 0.5057 | +0.0010 | [−0.0043, +0.0063] |

標準設定では Hayate が上回ったのが594問、同点469問、Kuromoji が上回ったのが604問。平均差の区間は標準・共通検索ともにゼロを含み、検索順位の優劣は判定できなかった。統計的な同等性を確認したわけでもない。

同じエンジン内で分割のみから共通検索へ変更すると、nDCG@10 は Hayate で −0.0007、Kuromoji で −0.0017 だった。両方の95%区間がゼロを含む。このデータではフィルターを加えることによる平均順位の改善は確認できなかった。数字を同一表記にそろえるなど、個々の検索要件については別に確認する必要がある。

### 内容語の抽出と移行時の差

標準アナライザーが残した語と、正解データから品詞で選んだ内容語の区間・原形を照合した。KWDLC では F1 が84.02% / 72.71%、UD Japanese GSD では69.17% / 76.45%で、順位が逆転した。Hayate は JUMAN 系辞書を使い、KWDLC の訓練部分で学習している。GSD は短単位で原形に表記の正規化も含む。分割規約への適合度がこの指標に影響する。

両者が同じ正解区間を出した語に限ると、KWDLC の読みの正解率は98.69% / 98.15%だった。区間込みの読み F1 は96.42% / 79.30%。分割の影響が大きい。母集団が異なるので、両指標の単純な差を分割エラー率にはできない。

標準設定で1文の出力語列が両者で完全一致したのは KWDLC で683 / 2,168文、GSD で145 / 543文。1語の差でも不一致になる。語列が一致しても開始・終了位置やフレーズ検索に使う位置情報が変わり得る。移行前に代表的な語を検証し、新しいインデックスに再索引することを勧める。

| 入力例 | 設定 | Hayate | Kuromoji |
|---|---|---|---|
| Ｃ＋＋とPythonの開発経験 | 標準 | `c++ python 開発 経験` | `c python 開発 経験` |
| 時給１，５００円、週３日から。 | 標準 | `時給 1,500 円 週 3 日` | `時給 1 500 円 週 3 日` |
| 時給１，５００円、週３日から。 | 共通検索 | `時給 1500 円 週 3 日` | `時給 1500 円 週 3 日` |
| 未経験ＯＫのアルバイト募集 | 標準 | `未経験だ ok アルバイト 募集` | `未 経験 ok アルバイト 募集` |

[Hayate の実出力](results/examples-hayate.tsv) ・ [Kuromoji の実出力](results/examples-kuromoji.tsv)。配列の各要素は開始位置、終了位置、語、絶対位置、位置長。オフセットは UTF-16 単位で終端を含まない。

### 機能別の固定例

[出力を見る前に作った期待値](cases.tsv)は11項目各12件。完全一致は131 / 132件と129 / 132件。Hayate は「帰りたい」で期待値の「帰る」「たい」に対して「帰り」「たい」を返した。Kuromoji は単一トークンの「零」「1,234.56」「０．５」を期待した数値に変換しなかった。この3例は keyword トークナイザーで入力を丸ごと渡した条件に限る。前段での分割によって数字フィルターの結果は変わる。固定例は仕様確認用の小規模テストで、一般的な正解率の推定には使わない。

## 再現手順

Linux x86-64、JDK 21、Python 3.12、tar、gzip、taskset を使う。リポジトリのルートで実行する。初回は配布物とデータを合わせて約1 GBを取得する。既存のノード、管理者権限、公式プラグインのインストールは不要。

```bash
mkdir -p build
python3 -m venv build/bench-venv
source build/bench-venv/bin/activate
python -m pip install -r benchmarks/analysis/requirements.txt
python benchmarks/analysis/run.py --cpu 2
```

CPU 2 が利用できない環境では `--cpu` を省略すると利用可能な最小番号を選ぶ。既定で現在のソースを ES9 向けにビルド・テストする。0.2.0 以外で測る場合は入力した版とハッシュを確認する。前回のダウンロードは `build/bench-cache/` に保存する。結果は毎回別の `build/analysis-*/results/` に作り、リポジトリ内の計測値は上書きしない。入力と予測はそれぞれ同じ実行ディレクトリの `input/` と `raw/` に置く。

手元の配布物を使う場合は次のように指定する。`--es-home` は展開済み Linux 版の lib と jdk だけを参照する。指定した配布物は信頼できるものを使う。`--prepare-only` を加えると入力生成、ZIP の展開、計測コードのコンパイルまでを確認できる。

```bash
python benchmarks/analysis/run.py --cpu 2 \
  --es-home /opt/elasticsearch-9.6.0 \
  --plugin "build/distributions/analysis-hayate-$(cat VERSION)-es9.zip"
```

保存済みの時間、順位、固定例、形態素集計から表だけを再生成する場合は次を実行する。出力先にはコピーを指定する。元の文を必要とする形態素の再採点には `python benchmarks/analysis/accuracy.py build/analysis-実行ID` を使う。

```bash
python benchmarks/analysis/test_metrics.py
out=$(mktemp -d)
cp -R benchmarks/analysis/results "$out/"
python benchmarks/analysis/summarize.py "$out/results"
diff -ru benchmarks/analysis/results "$out/results"
```

## 測定方法

### 構成とプロファイル

[AnalysisBench.java](AnalysisBench.java) が Elasticsearch の PluginsLoader、PluginsService、AnalysisModule からインデックスの Analyzer を組み立てる。公式側のみ Lucene の日本語解析 JAR を含む。汎用の keyword と whitespace はサーバーの analysis-common モジュールを起動せず、同じ Lucene のトークナイザーを登録する。ユーザー辞書は指定しない。

以下の `X` に `hayate` または `kuromoji` を入れる。分割のみと共通検索のトークナイザーは、ともに `mode=search`、`discard_punctuation=true`、`discard_compound_token=true`。共通検索はこの測定で定義したカスタム設定。標準アナライザーは各実装の既定設定で、幅の正規化や除外語などの処理が異なる。

| ID | 解析処理 |
|---|---|
| `raw` | X_tokenizer |
| `standard` | 標準アナライザー X |
| `search` | X_iteration_mark → X_tokenizer → X_baseform → X_part_of_speech → ja_stop → X_number → X_stemmer → lowercase |
| `reading` | X_tokenizer → X_readingform |
| `completion` | X_completion アナライザーの index モード |
| `typing` | X_completion アナライザーの query モード。検索語のみ |

固定例では数値・長音・小書き仮名は keyword の後、踊り字は keyword の前、ja_stop は whitespace の後に適用。原形・品詞・読み・ローマ字は上記の分割器の後に対象フィルターだけを適用した。ローマ字は `use_romaji=true`。補完は index で、同位置の候補順だけを無視する。

### 速度

- Xeon Platinum 8573C の論理 CPU 2 を taskset で指定。ES 同梱の OpenJDK 27.0.1.1、ヒープ768 MiB、Serial GC、1スレッド。Lucene 10.5.2 はこの JDK で Vector API に関する警告を出した。両者で同じ JVM 条件を使った。
- 入力読込、プラグイン登録、初回のモデル読込、JVM 起動は計測外。解析器を再利用し、入力ごとに TokenStream の取得、reset、全トークン消費、end、close までを計測する。語の全 UTF-16 単位と位置情報をハッシュに含め、各回の出力が変われば失敗する。
- 起動順を H→K、K→H、H→K、K→H として直列で計8 JVM。各 JVM で全条件を2周ウォームアップ後、乱数シードを固定して順序を変え5周計測。1サンプルはコーパス全体を入力262,144バイト以上になるまで整数回繰り返す。ウォームアップは半分のバイト数を下限とする。
- [速度集計](results/speed.tsv)は経過時間から求めた処理量の JVM 内中央値、さらに4 JVM の中央値。倍率は丸め前の処理量の比。CPU 時間での集計と入力1件あたりの時間も掲載。各回の生データは `times-起動番号-エンジン.tsv`。索引構築、クエリー実行、ネットワーク、HTTP、同時アクセスの時間は含まない。

### 検索順位

[Evaluate.java](Evaluate.java) が [JQaRA test](https://huggingface.co/datasets/hotchpotch/JQaRA) の全1,667問について、各問の候補100件を並べ替える。全体で166,700組、うち正例16,204組。文書 ID の重複を除いた144,372文書のタイトルと本文を空白でつないで索引する。質問だけを検索に使う。候補とラベルを固定しており、全文書からの候補生成能力や求人検索の関連度は測っていない。

- `raw`、`standard`、`search` ごとに文書と質問を同じ解析器で処理する。Lucene BM25（k1=1.2、b=0.75）、QueryBuilder の OR、候補 ID の FILTER を使用する。文書頻度などは全体の索引から得る。スコア0の候補も残し、同点は文書 ID の SHA-256 順で決める。
- 上位10件の二値ラベルと正例総数を [Hayate](results/ranks-hayate.tsv)・[Kuromoji](results/ranks-kuromoji.tsv) 別に保存。最後の列は先頭のゼロも含めて文字列として読む。`matches` はスコアが正の候補数。
- [ranking.py](ranking.py) で質問ごとの nDCG@10、MRR@10、Recall@10、Hit@1、Hit@10 を算術平均する。nDCG は各正例を 1 / log₂(順位 + 1) で重み付けし理想順位の値で割る。MRR は最初の正例の逆順位で上位10件になければ0。Recall は正例総数のうち上位10件に入った割合。Hit は指定順位内に正例があれば1。
- 1,667問を復元抽出し、両者と全設定で同じ質問を対応させた平均差の2.5・97.5パーセンタイルを報告する。PCG64、seed 20261230、10,000回。主指標は nDCG@10。区間はこの質問集合に関するもので、多重比較の補正は行わない。[設定間の差](results/filter-effect.tsv)と[エンジン間の差](results/ranking.tsv)を分けた。

### 形態素と内容語

[corpora.py](corpora.py) で正解を構成し、[accuracy.py](accuracy.py) で文ごとの区間集合を照合する。全体の正解数・予測数・一致数を合計して micro 適合率・再現率・F1 を計算する。原文で記号・句読点・空白だけからなる区間は両側から除く。

- [KWDLC](https://github.com/ku-nlp/KWDLC) は split_for_pas の test 2,195文から train と文字列が一致する20文を除外し、重複7文を除いた。JUMAN/KNP の名詞・動詞・形容詞・副詞を内容語とした。
- [UD Japanese GSD r2.19](https://github.com/UniversalDependencies/UD_Japanese-GSD) はテスト543文。CoNLL-U の NOUN、PROPN、NUM、VERB、ADJ、ADV を内容語とした。語彙素の読みや発音形を表層の読みとして扱わず、読みの正解率は KWDLC のみで採点した。
- 分割は UTF-16 の開始・終了、原形は区間と原形の文字列、読みは区間とカタカナ化した読みを照合する。読みの正解がない領域だけに含まれる予測は除外し、評価対象の語をまたぐ結合は誤りになる。
- 標準・共通検索では、内容語の区間と原形に対してフィルター適用後の全出力を採点する。正解と予測の両方を NFKC で正規化し、小文字にし、全体がカタカナブロックで4文字以上の語末の長音を1個削る。残った機能語は誤検出に含める。この規則は評価用で、BM25 検索には追加していない。
- [形態素全体](results/morphology.tsv)・[両者が正しく分割した区間だけの集計](results/shared.tsv)・[両者の語列と位置の一致数](results/agreement.tsv)を別々に保存する。

### 入力の出典

本文、学習モデルのコピー、外部配布 ZIP は計測結果に含めない。公開元と固定版、SHA-256、配布条件へのリンクは [corpora.json](results/corpora.json) と [retrieval.json](results/retrieval.json) に記載した。KWDLC は配布元の更新・削除に関する案内に従う。UD Japanese GSD は UD Japanese GSD contributors、JQaRA は Yuichi Tateno、質問は JAQKET、記事は日本語版 Wikipedia の各執筆者による。[CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/) 等の各配布条件を参照する。求人原稿と検索語は [Hayate 0.5.0 の自作例](https://github.com/sugishun-tech/hayate/tree/af1e50c1064272171cc37998bf6f328e123002e5/bench/data)を使用した。
