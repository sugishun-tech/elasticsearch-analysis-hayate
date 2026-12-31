# elasticsearch-analysis-hayate

Elasticsearch 8.19.x / 9.x 用の日本語解析プラグイン。検索用の `text` フィールドには `"analyzer": "hayate"` を指定する。

[Releases](https://github.com/sugishun-tech/elasticsearch-analysis-hayate/releases) の **Assets** から各ノードに合う ZIP を選ぶ。`Source code` はインストールに使えない。

| ノード | 8.19.x 用の末尾 | 9.x 用の末尾 |
|---|---|---|
| Hayate 単独 | `-es8.zip`（coexist なし） | `-es9.zip`（coexist なし） |
| 公式 analysis-kuromoji と併用 | `-coexist-es8.zip` | `-coexist-es9.zip` |

ZIP が未公開なら JDK 21、Python 3.10 以上、make で作れる。

```sh
git clone https://github.com/sugishun-tech/elasticsearch-analysis-hayate.git
cd elasticsearch-analysis-hayate
make test       # 併用時は代わりに make coexist
ls build/distributions/*.zip
```

選んだ ZIP を展開せず、各ノードに `/tmp/analysis-hayate.zip` という名前で置く。Debian 版の新規インストール例を示す。

```sh
sudo /usr/share/elasticsearch/bin/elasticsearch-plugin install --batch file:///tmp/analysis-hayate.zip &&
  sudo systemctl restart elasticsearch
```

Kibana Dev Tools で分割結果が `すもも も もも も もも の うち` になることを確認する。

```http
POST /_analyze
{ "tokenizer": "hayate_tokenizer", "text": "すもももももももものうち" }
```

[モデル選択（juman・ipadic・unidic）](docs/analysis.md#モデルを選ぶ) ・ [設定・辞書・検索例](docs/analysis.md) ・ [更新・ビルド・検証](docs/development.md) ・ [ベンチマーク](benchmarks/analysis/README.md)
