# elasticsearch-analysis-hayate

Elasticsearch で日本語を分割・検索する [hayate](https://github.com/sugishun-tech/hayate) プラグイン。Kuromoji のライブラリや辞書は不要。

## インストール

[Releases](https://github.com/sugishun-tech/elasticsearch-analysis-hayate/releases) の **Assets** から Elasticsearch 9.x は `-es9.zip`、8.19.x は `-es8.zip` で終わるファイルを選ぶ。公式 `analysis-kuromoji` があるノードでは **`-coexist-` 付き**、ないノードでは **`-coexist-` なし** を使う。`Source code (zip)` はインストール不可。

**配布 ZIP がない場合** は JDK 21、Python 3.10 以上、make のある環境で次を実行する。

```sh
git clone https://github.com/sugishun-tech/elasticsearch-analysis-hayate.git
cd elasticsearch-analysis-hayate
make test       # 単独版
# make coexist  # 公式 Kuromoji と併用する場合はこちら
ls build/distributions/*.zip
```

対象の ZIP を展開せず各ノードの `/tmp` に置く。以下は Debian パッケージ版の例。ファイル名を手元の ZIP に合わせ、各ノードで順に実行する。

```sh
zip=/tmp/analysis-hayate-0.2.0-es9.zip
ls -l "$zip" &&
  sudo /usr/share/elasticsearch/bin/elasticsearch-plugin install --batch "file://$zip" &&
  sudo systemctl restart elasticsearch
```

tar 版は展開先で `bin/elasticsearch-plugin install --batch file:///tmp/analysis-hayate-0.2.0-es9.zip` を実行して再起動する。

## 動作確認

Kibana の Dev Tools で実行する。

```http
POST /_analyze
{
  "tokenizer": "hayate_tokenizer",
  "text": "すもももももももものうち"
}
```

`tokens` の各 `token` が `すもも も もも も もも の うち` になれば成功。検索用の text フィールドには `"analyzer": "hayate"` を指定する。

Kuromoji からは解析コンポーネント名の `kuromoji` を `hayate` に置換する。`ja_stop` などはそのまま使える。分割結果や品詞は異なる場合があるため、新しいインデックスに再索引して確認する。

[設定と検索例](docs/analysis.md) ・ [更新・削除・リリース](docs/development.md) ・ [Kuromoji との速度・精度比較](benchmarks/analysis/README.md)
