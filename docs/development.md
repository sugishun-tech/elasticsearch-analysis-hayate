# ビルド、検証、リリース

## 構成

[Elasticsearch の安定版プラグイン API](https://www.elastic.co/docs/extend/elasticsearch/creating-stable-plugins) を採用した。メジャーバージョン単位で別の ZIP を作成し、同じメジャーのビルド対象以上のバージョンで使う。

| ZIP の末尾 | ビルド対象 | Lucene | クラスの Java バージョン |
|---|---|---|---|
| `-es8.zip` | 8.19.0 | 9.12.2 | 17 |
| `-es9.zip` | 9.0.0 | 10.1.0 | 21 |

[C 版](https://github.com/sugishun-tech/hayate)の推論を Java に移植した。C の SIMD や mmap は使わない。速度は [Java 版のベンチマーク](../benchmarks/analysis/README.md)を参照。

- `Boundary` は辞書オートマトンと量子化した境界分類器、`Tags` は表記辞書・品詞・文脈の決定木を扱う。
- `Engine` はカナ合成、境界の再判定、同じ仮名の反復、書式の保護、追加辞書、タグ付けをまとめる。`HayateTokenizer` は Reader を読み、原文の位置と形態素情報を Lucene 属性に渡す。
- `models/`（juman）、`models/ipadic/`、`models/unidic/` にある `refine.bin` と `tags.bin` の組はそれぞれ C 版と同一。[学習手順と評価](https://github.com/sugishun-tech/hayate/blob/0.7.0/docs/models.md)を参照。プラグインの JAR に格納し、ビルド時と初回読み込み時に SHA-256 を照合する。初回に使った組を読み込み、モデル別に共有する。複数を使う場合、必要な JVM ヒープにはモデルの展開と初期化用の一時配列を含めて余裕を持たせる。
- プラグインは独自のネイティブライブラリ、外部プロセス、ネットワーク、追加のファイル権限を使わない。出典・辞書の配布条件は [NOTICE.txt](../NOTICE.txt) と [licenses](../licenses/) に収録した。

## ビルド

JDK 21 の `java` と `javac`、Python 3.10 以上を PATH に置く。Makefile は Python スクリプトの呼び出し用。初回は Maven Central からコンパイル用の JAR を取得し、[固定の SHA-256](../tools/dependencies.sha256) と照合する。外部の解析器や辞書は取得しない。Elasticsearch のプラグイン API、Lucene core、analysis-common はホストから読み込む。

```sh
make test
# 公式 Kuromoji と同時に入れる場合の ZIP
make coexist
# 9 系のみを作る場合
make test ES=9
# 取得済み依存だけで再ビルド
python3 tools/build.py --offline --test
(cd build/distributions && sha512sum -c ./*.sha512)
```

出力は `build/distributions/`。プラグイン ZIP はルート直下に `stable-plugin-descriptor.properties`、`named_components.json`、本体 JAR 1個とライセンス類を含む。ビルド時に追加 JAR・想定外のクラスやリソース・Kuromoji への参照がないことを検査する。GitHub のソース ZIP はインストールには使えない。

## C 版との照合

C 版を隣に取得してビルドする。両方を開発中ならローカルの作業ツリーを指定できる。CI が参照する C のタグは[ワークフロー](../.github/workflows/ci.yml)に記載している。

```sh
# 未取得の場合
git clone --branch 0.7.0 https://github.com/sugishun-tech/hayate.git ../hayate
make -C ../hayate -j2 build/hayate
make parity HAYATE=../hayate
```

`make parity` は単体試験後、9分野の例文・正解付き作例・Unicode 境界例・固定シードの生成文を3モデルで比較し、共通の追加辞書でも試す。C CLI と JAR 内の [raw トークナイザー](analysis.md#c-版と同じ分割を使う)から得た表層・原形・品詞・読み・活用型・活用形・未知語フラグと EOS をバイト単位で照合する。Java の原文に対する UTF-16 区間、最終オフセット、位置の増分と長さも検査する。これは実装間の一致を測る試験で、言語的な正解率は測らない。

```sh
# 任意の UTF-8 原文を1行1文で照合する例
make parity ES=9 HAYATE=../hayate CORPUS=../hayate/bench/data/jobs.txt
# 同じ7列 TSV を C 側で .hyd にコンパイルし、Java 側では直接読む
python3 tools/build.py --es 9 --hayate ../hayate --dictionary ../hayate/examples/user.tsv \
  --corpus ../hayate/bench/data/jobs.txt
```

## 自作モデルを使う

[C 版の学習と移植例](https://github.com/sugishun-tech/hayate/blob/main/docs/customization.md#java-版への移植)で作ったディレクトリを `--models` に指定する。`refine.bin` と `tags.bin` のサイズと SHA-256 は検証後に JAR 内の `models.properties` に自動で記録する。指定した2ファイルはカスタム版 ZIP 内の `juman` を置き換える。`ipadic` と `unidic` は引き続き同梱される。既定の `models/` と通常版 ZIP は変更しない。

```sh
python3 tools/build.py --models ../hayate/build/retrained --hayate ../hayate \
  --corpus ../hayate/build/jobs-data/input.txt
(cd build/custom/distributions && sha512sum -c ./*.sha512)
```

- 旧版の学習結果に `SHA256SUMS` がない場合は、検証済みの学習出力先で `sha256sum refine.bin tags.bin > SHA256SUMS` を実行する。不一致が出たら先にモデルの出所と組み合わせを調べる。
- `--hayate` は参照用 CLI の `-M` にも同じモデルを渡す。`--test` には標準モデル固有の期待値があるため、独自モデルの検証では `--corpus` を使う。`--coexist` と `--es 8` / `--es 9` も利用できる。
- 成果物は `build/custom/distributions/`。同じプラグインバージョンなら次回のビルドで同名 ZIP を置き換える。モデルごとに元データの配布条件、ハッシュ、評価結果、旧 ZIP を保存する。差し替えはそのモデルを選ぶノード内の全インデックスに影響する。検証環境で検索結果を比較し、配備後は新しい索引を作成する。

## Elasticsearch との結合試験

テスト用に展開した Linux tar 配布版を使う。以下は 9 系の例。8 系では `ES=8` と 8.19 系の展開先を使う。

```sh
make test ES=9
export ES_HOME=/tmp/elasticsearch-9.6.0
ZIP=build/distributions/analysis-hayate-$(cat VERSION)-es9.zip
python3 tools/registry.py "$ES_HOME" "$ZIP"
python3 tools/smoke.py "$ES_HOME" "$ZIP"
```

- `registry.py` は配布版の JDK とサーバーライブラリを使い、一時ディレクトリで ZIP を展開する。Elasticsearch の PluginsLoader、AnalysisModule、TransportAnalyzeAction を通して解析し、インデックス別の辞書設定と Lucene のインメモリ索引・検索も検査する。ノードや HTTP 接続は不要。サーバー内部 API を参照するテストはプラグイン本体から分離した。
- `smoke.py` は初期状態の配布版を必要とする。非 root で実行する。公式 CLI で ZIP をインストールし、ループバック限定の使い捨てノードを起動する。テスト中のみ認証と機械学習を停止する。プラグイン一覧、HTTP での解析、文書を登録した後の検索を確認して停止・削除する。配布版の logs に GC ログが残り得る。運用中のディレクトリには向けない。

### 移行時の回帰試験

`RegistryTest.migration` は 0.1.0 で公式版と照合した20例を固定し、語、開始・終了オフセット、位置、位置長を検査する。任意の入力に対して解析結果の一致を保証するものではない。ビルド・テスト・CI のいずれにも公式版の ZIP は不要。

```sh
make coexist ES=9
python3 tools/registry.py "$ES_HOME" "build/distributions/analysis-hayate-$(cat VERSION)-coexist-es9.zip"
```

併用版は他のプラグインと名前が重複する3つのフィルターの登録を省く。本体 JAR は単独版と同じ。併用版の試験も Hayate 単体で実行し、名前の重複を避けた設定を確認する。

## GitHub Actions とタグ

[ワークフロー](../.github/workflows/ci.yml)は main とプルリクエストでビルド、C との照合、結合試験、使い捨てノードでの HTTP 試験を行う。参照先の C タグが公開済みか確認してから Java 版を push する。

[VERSION](../VERSION) と[変更履歴](../CHANGELOG.md)を更新し、main の検証成功後に同じコミットへ先頭に v のないタグを付ける。タグの push で両系統のテスト成功後に ZIP と SHA-512 を Releases に公開する。

```sh
version=$(cat VERSION)
python3 tools/check_tag.py "$version" &&
  git tag -a "$version" -m "analysis-hayate $version" &&
  git push origin "refs/tags/$version"
```

既存タグの再実行は [Actions](https://github.com/sugishun-tech/elasticsearch-analysis-hayate/actions/workflows/ci.yml) の **Run workflow** で `main` を選び、`tag` に対象の数字3組を入力する。空欄は検証のみ。既存リリースでは未掲載のファイルだけを追加し、同名ファイルの内容が違えば停止する。

## 更新と削除

新規導入は [README](../README.md) を参照。tar 版は展開先を `ES_HOME` とし、`"$ES_HOME/bin/elasticsearch-plugin" install --batch file:///tmp/analysis-hayate.zip` でインストールして再起動する。

インデックスが参照中の解析器を削除すると、そのインデックスが利用できなくなる。使用箇所を確認し、必要なデータの移行・再索引を先に済ませる。更新は対象ノードを停止してから旧版を削除し、対応する新しい ZIP をインストールして再起動する。全ノードで同じバージョンと設定を使う。

```sh
"$ES_HOME/bin/elasticsearch-plugin" list
"$ES_HOME/bin/elasticsearch-plugin" remove analysis-hayate
```
