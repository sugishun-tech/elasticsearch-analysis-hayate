# ビルド、検証、リリース

## 構成

リポジトリ名は [旧 Kuromoji リポジトリ](https://github.com/elastic/elasticsearch-analysis-kuromoji) に合わせた `elasticsearch-analysis-hayate`。プラグイン名は現行の [analysis-kuromoji](https://www.elastic.co/docs/reference/elasticsearch/plugins/analysis-kuromoji) と同じ命名規則の `analysis-hayate` とした。Elastic 公式の配布リストには含まれないため、インストール時は ZIP の絶対パスを指定する。

[Elasticsearch の安定版プラグイン API](https://www.elastic.co/docs/extend/elasticsearch/creating-stable-plugins) を採用した。メジャーバージョン単位で別の ZIP を作成し、同じメジャーのビルド対象以上のバージョンで使う。

| ZIP の末尾 | ビルド対象 | Lucene | クラスの Java バージョン |
|---|---|---|---|
| `-es8.zip` | 8.19.0 | 9.12.2 | 17 |
| `-es9.zip` | 9.0.0 | 10.1.0 | 21 |

実装は [hayate 0.5.0](https://github.com/sugishun-tech/hayate/tree/af1e50c1064272171cc37998bf6f328e123002e5) の C 版の推論を Java に移植したもの。C の SIMD 最適化やファイルの mmap は使わない。C 版の速度の計測値はこのプラグインには適用できない。

- `Boundary` は辞書オートマトンと量子化した境界分類器、`Tags` は表記辞書・品詞・文脈の決定木を扱う。
- `Engine` はカナ合成、境界の再判定、同じ仮名の反復、書式の保護、追加辞書、タグ付けをまとめる。`HayateTokenizer` は Reader を読み、原文の位置と形態素情報を Lucene 属性に渡す。
- 学習済みの `models/refine.bin` と `models/tags.bin` は C 版と同一。プラグインの JAR に格納し、ビルド時と解析時に SHA-256 を照合する。必要な JVM ヒープにはモデルの展開と初期化用の一時配列を含めて余裕を持たせる。
- プラグインは独自のネイティブライブラリ、外部プロセス、ネットワーク、追加のファイル権限を使わない。出典・辞書の配布条件は [NOTICE.txt](../NOTICE.txt) と [licenses](../licenses/) に収録した。

## ビルド

JDK 21 の `java` と `javac`、Python 3.10 以上を PATH に置く。Makefile は Python スクリプトの呼び出し用。初回は Maven Central からコンパイル用の JAR を取得し、[固定の SHA-256](../tools/dependencies.sha256) と照合する。Lucene の `lucene-analysis-kuromoji` のみを未改変で同梱する。ライセンスと IPADIC の配布条件は同 JAR の `META-INF` にある。Elasticsearch のプラグイン API、Lucene core、analysis-common はホストから読み込む。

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

出力は `build/distributions/`。プラグイン ZIP はルート直下に `stable-plugin-descriptor.properties`、`named_components.json`、本体 JAR、Lucene 日本語解析 JAR とライセンス類を含む。GitHub のソース ZIP はインストールには使えない。

## C 版との照合

```sh
git clone --branch 0.5.0 --depth 1 https://github.com/sugishun-tech/hayate.git ../hayate
make -C ../hayate -j2 build/hayate
make parity HAYATE=../hayate
# 任意の UTF-8 テキストも比較できる
make parity ES=9 HAYATE=../hayate CORPUS=/path/to/input.txt
```

既定の照合は C 版の自作9分野と正解付きの作例、境界例、乱数シード固定の生成文を使う。各行を同じ条件で C と Java に渡し、フィルター適用前の表層・原形・品詞・読み・活用型・活用形・未知語フラグ、EOS をバイト単位で照合する。Java の各区間が元の UTF-16 文字列に一致することも検査する。

0.0.1 では既定の1,454行と KWDLC の訓練・開発・評価用16,051行、計308,522語で上記の出力が一致した。これは移植の一致を測る試験で、正解ラベルに対する精度の試験とは別。KWDLC 本文は同梱していない。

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

0.0.1 の作成時に 8.19.0、8.19.27、9.0.0、9.6.0 で公式 CLI のインストールと削除、`registry.py` の検査を確認した。実行環境の Unix ソケットと procfs の制約でノードの起動は完了せず、HTTP 経由の確認は CI のテストに含めている。

### 公式 Kuromoji との比較

配布版と同じバージョンの公式 ZIP を用意し、両方を一時ディレクトリに展開して照合する。以下は9系の例。

```sh
make coexist ES=9
python3 tools/registry.py "$ES_HOME" \
  "build/distributions/analysis-hayate-$(cat VERSION)-coexist-es9.zip" \
  --kuromoji /tmp/analysis-kuromoji-9.6.0.zip
```

`RegistryTest.migration` では同じ設定のコンポーネント名を置換し、語・開始位置・終了位置・トークン位置・位置長を比較する。単独版でも期待値を確認する。比較対象は両エンジンで一致が期待できる例で、未知語を含む任意の日本語の一致は保証しない。CI では公式 ZIP の SHA-512 も固定する。

## GitHub Actions とタグ

[ワークフロー](../.github/workflows/ci.yml) は main への push、プルリクエスト、手動実行、タグの push で起動する。8.19.27 と 9.6.0 のジョブでビルド、C との照合、結合試験、使い捨てノードでの HTTP 試験を行う。

### 既存タグの ZIP を公開する

[Actions → Build, test and release](https://github.com/sugishun-tech/elasticsearch-analysis-hayate/actions/workflows/ci.yml) で **Run workflow** を開く。ブランチを `main` にして、入力欄 `tag` に `0.0.1` を指定する。空欄なら検証だけを行う。CLI なら次のコマンドで実行できる。

```sh
gh workflow run ci.yml --ref main -f tag=0.0.1
```

指定したタグのソースを取得し、VERSION の一致と両系統の検査を確認してから 単独版と併用版の ZIP および SHA-512 を公開する。0.0.1 は単独版だけを公開する。既存リリースでは不足分だけを追加し、同名ファイルの内容が違えば停止する。下書きの公開は GitHub 上で行う。main の push やその再実行だけではリリースしない。

### 新しいバージョン

VERSION と変更履歴を更新してコミットし、main の検証成功後にタグを push する。先頭に v を付けない。

```sh
version=$(cat VERSION)
git tag -a "$version" -m "analysis-hayate $version"
git push origin "refs/tags/$version"
```

## 更新と削除

インデックスが参照中の解析器を削除すると、そのインデックスが利用できなくなる。使用箇所を確認し、必要なデータの移行・再索引を先に済ませる。更新は対象ノードを停止してから旧版を削除し、対応する新しい ZIP をインストールして再起動する。全ノードで同じバージョンと設定を使う。

```sh
"$ES_HOME/bin/elasticsearch-plugin" list
"$ES_HOME/bin/elasticsearch-plugin" remove analysis-hayate
```
