import 'dart:convert';
import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;

import 'package:pearead/services/legado_source_io.dart';

class _FakeClient extends http.BaseClient {
  _FakeClient(this._responses);

  final Map<String, Uint8List> _responses;
  final List<String> requested = [];

  @override
  Future<http.StreamedResponse> send(http.BaseRequest request) async {
    final url = request.url.toString();
    requested.add(url);
    final body = _responses[url];
    if (body == null) {
      return http.StreamedResponse(Stream.value(Uint8List(0)), 404,
          request: request);
    }
    return http.StreamedResponse(Stream.value(body), 200, request: request);
  }
}

void main() {
  test('yuedu rsssource 导入会解析目录并合并多个书源', () async {
    const rssJson = '[{"sourceName":"喵公子书源管理",'
        '"sourceUrl":"http://yuedu.miaogongzi.net/gx.html"}]';
    const catalogHtml = '''
      <a href="http://other.example">忽略</a>
      <a href="yuedu://booksource/importonline?src=http%3A%2F%2Fsrc.example%2Fa.json">导入 A</a>
      <a href="yuedu://booksource/importonline?src=http://src.example/b.json&amp;x=1">导入 B</a>
      <a href="yuedu://booksource/importonline?src=http://src.example/b.json">重复 B</a>
    ''';
    final client = _FakeClient({
      'http://yuedu.miaogongzi.net/shuyuan/miaogongziDY.json':
          utf8.encode(rssJson),
      'http://yuedu.miaogongzi.net/gx.html':
          utf8.encode(catalogHtml),
      'http://src.example/a.json':
          utf8.encode('[{"bookSourceName":"A","bookSourceUrl":"http://a"}]')
,
      'http://src.example/b.json':
          utf8.encode('[{"bookSourceName":"B","bookSourceUrl":"http://b"}]')
,
    });

    final sources = await LegadoSourceIo.importFromYueduLink(
      'yuedu://rsssource/importonline?src=http://yuedu.miaogongzi.net/shuyuan/miaogongziDY.json',
      client: client,
    );

    expect(sources.map((s) => s.bookSourceName), ['A', 'B']);
    expect(client.requested.length, 4);
    expect(LegadoSourceIo.isYueduImportLink(
        'yuedu://rsssource/importonline?src=http://x'), isTrue);
  });

  test('yuedu booksource 导入直接拉取书源 JSON', () async {
    final client = _FakeClient({
      'http://src.example/one.json': utf8.encode(
              '[{"bookSourceName":"单源","bookSourceUrl":"http://one"}]')
,
    });
    final sources = await LegadoSourceIo.importFromTextOrUrl(
      'yuedu://booksource/importonline?src=http://src.example/one.json',
      client: client,
    );
    expect(sources.length, 1);
    expect(sources.first.bookSourceName, '单源');
  });

  test('订阅目录页解析出分类标题、附注与去重导入链接', () {
    const html = '''
      <div class="aui-flex b-line">
        <div class="aui-flex-box"><h1>源仓库书源</h1><span><em>2025年11月25日更新</em><em>463个</em></span></div>
        <a href="yuedu://booksource/importonline?src=https://shuyuan.nyasama.cc/cdn/a.json&amp;x=1"><button>一键导入</button></a>
      </div>
      <div class="aui-flex b-line">
        <div class="aui-flex-box"><h1>XIU2精品书源</h1><span><em>2026年8月更新</em></span></div>
        <a href="https://gh.ns114.cc/github.com/XIU2/Yuedu/raw/refs/heads/master/shuyuan"><button>一键导入</button></a>
      </div>
      <div class="aui-flex b-line">
        <div class="aui-flex-box"><h1>重复条目</h1></div>
        <a href="yuedu://booksource/importonline?src=https://shuyuan.nyasama.cc/cdn/a.json"><button>一键导入</button></a>
      </div>
      <a href="https://www.bilibili.com/opus/123">点击前往</a>
    ''';
    final entries = LegadoSourceIo.parseCatalogHtml(html);
    expect(entries.length, 2);
    expect(entries[0].title, '源仓库书源');
    expect(entries[0].note, '2025年11月25日更新 · 463个');
    expect(entries[0].srcUrl, 'https://shuyuan.nyasama.cc/cdn/a.json');
    expect(entries[1].title, 'XIU2精品书源');
    expect(entries[1].note, '2026年8月更新');
  });

  test('订阅源选择性导入只拉取勾选的目录链接', () async {
    const rssUrl = 'yuedu://rsssource/importonline?src=http://yuedu.miaogongzi.net/shuyuan/miaogongziDY.json';
    const rssJson = '[{"sourceName":"喵公子书源管理","sourceUrl":"http://yuedu.miaogongzi.net/gx.html"}]';
    const catalogHtml = '''
      <h1>源仓库书源</h1><em>463个</em>
      <a href="yuedu://booksource/importonline?src=http://src.example/a.json">一键导入</a>
      <h1>XIU2精品书源</h1>
      <a href="yuedu://booksource/importonline?src=http://src.example/b.json">一键导入</a>
    ''';
    final client = _FakeClient({
      'http://yuedu.miaogongzi.net/shuyuan/miaogongziDY.json': utf8.encode(rssJson),
      'http://yuedu.miaogongzi.net/gx.html': utf8.encode(catalogHtml),
      'http://src.example/b.json': utf8.encode(
          '[{"bookSourceName":"B源","bookSourceUrl":"http://b"}]'),
    });
    final rule = await LegadoSourceIo.fetchSubscriptionRule(rssUrl, client: client);
    expect(rule.name, '喵公子书源管理');
    expect(rule.catalogUrl, 'http://yuedu.miaogongzi.net/gx.html');
    final entries = await LegadoSourceIo.fetchCatalogEntries(rule.catalogUrl, client: client);
    expect(entries.length, 2);
    final merged = await LegadoSourceIo.importCatalogEntries(
      [entries[1]],
      client: client,
    );
    expect(merged.map((s) => s.bookSourceName), ['B源']);
    expect(client.requested, isNot(contains('http://src.example/a.json')));
  });
}
