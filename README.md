# elasticsearch-analysis-hayate

[hayate 0.5.0](https://github.com/sugishun-tech/hayate/tree/0.5.0) の日本語形態素解析を Elasticsearch で使うためのコミュニティプラグイン。Java 実装と学習済みモデルを同梱。ノードに Python、共有ライブラリ、外部サービスは不要。

## インストール

[Releases](https://github.com/sugishun-tech/elasticsearch-analysis-hayate/releases) の ZIP を展開せず、停止した各ノードで次のコマンドを実行してから起動する。ローカルで作る場合は JDK 21 と Python 3.10 以上で `make test` を実行し、`build/distributions/` の ZIP を使う。

| Elasticsearch | インストール用 ZIP |
|---|---|
| 9.x | `analysis-hayate-0.0.1-es9.zip` |
| 8.19.x | `analysis-hayate-0.0.1-es8.zip` |

```sh
"$ES_HOME/bin/elasticsearch-plugin" install file:///tmp/analysis-hayate-0.0.1-es9.zip
```

## 使い方

Kibana の Dev Tools で実行する。表層をそのまま使う場合は `hayate_tokenizer` を指定する。

```http
POST /_analyze
{
  "tokenizer": "hayate_tokenizer",
  "text": "すもももももももものうち"
}
```

分割結果は `すもも も もも も もも の うち`。検索用の `hayate` は原形と検索キーを使い、例えば「働いた」を「働く」にそろえる。

```http
PUT /jobs
{
  "mappings": {
    "properties": {
      "body": { "type": "text", "analyzer": "hayate" }
    }
  }
}

PUT /jobs/_doc/1?refresh=true
{ "body": "東京で働いた。" }

GET /jobs/_search
{ "query": { "match": { "body": "働く" } } }
```

[設定・辞書・読み検索](docs/analysis.md) ・ [ビルド・検証・リリース](docs/development.md) ・ [出典と配布条件](NOTICE.txt)
