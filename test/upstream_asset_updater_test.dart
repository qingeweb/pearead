import 'dart:convert';
import 'dart:typed_data';

import 'package:archive/archive.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:pearead/services/core_library_binary.dart';
import 'package:pearead/services/upstream_asset_updater.dart';

class _FakeClient extends http.BaseClient {
  _FakeClient(this.handler);

  final http.Response Function(String url) handler;

  @override
  Future<http.StreamedResponse> send(http.BaseRequest request) async {
    final url = request.url.toString();
    final resp = handler(url);
    return http.StreamedResponse(
      Stream<List<int>>.value(resp.bodyBytes),
      resp.statusCode,
      headers: resp.headers,
    );
  }
}

void main() {
  test('镜像通道只改写 GitHub 域名，其他地址保持原样', () {
    const mirror = UpstreamMirror('gh-proxy', 'https://gh-proxy.com/');
    expect(
      mirror.rewrite('https://github.com/ui70/novel-core/releases/download/a.so'),
      'https://gh-proxy.com/https://github.com/ui70/novel-core/releases/download/a.so',
    );
    expect(
      mirror.rewrite('https://raw.githubusercontent.com/a/b/main/x.json'),
      'https://gh-proxy.com/https://raw.githubusercontent.com/a/b/main/x.json',
    );
    expect(
      mirror.rewrite('https://example.com/x.json'),
      'https://example.com/x.json',
    );
    expect(
      const UpstreamMirror('直连', '').rewrite('https://github.com/a'),
      'https://github.com/a',
    );
  });

  test('解析上游 SHA256SUMS 与当前 ABI 资产名', () {
    const sums = '''
d9811babe25df46571a52ad412a5b948d5c4da4986a06f0534bc0c9ec5c79e39 *fqapi_core-1.0.209+225-android-arm64.so
3a1bb3e0052d51dae456f1a8c3f5119f28b448ad7ac72b203cd6a4b2ae389bc4  fqapi_core-1.0.209+225-android-armv7.so
''';
    final parsed = UpstreamAssetUpdater.parseSha256Sums(sums);
    expect(
      parsed['fqapi_core-1.0.209+225-android-arm64.so'],
      'd9811babe25df46571a52ad412a5b948d5c4da4986a06f0534bc0c9ec5c79e39',
    );
    expect(
      UpstreamAssetUpdater.coreAssetName(
        CoreLibraryTarget.androidArm64,
        '1.0.209+225',
      ),
      'fqapi_core-1.0.209+225-android-arm64.so',
    );
    expect(
      UpstreamAssetUpdater.coreAssetName(
        CoreLibraryTarget.androidArmv7,
        '1.0.209+225',
      ),
      'fqapi_core-1.0.209+225-android-armv7.so',
    );
  });

  test('从插件 ZIP 读取 manifest.json 版本', () {
    final archive = Archive();
    archive.addFile(
      ArchiveFile(
        'manifest.json',
        utf8.encode(
          jsonEncode({'id': 'org.pearead.novel_official', 'version': '1.2.4'}),
        ).length,
        Uint8List.fromList(
          utf8.encode(
            jsonEncode({'id': 'org.pearead.novel_official', 'version': '1.2.4'}),
          ),
        ),
      ),
    );
    final bytes = ZipEncoder().encode(archive);
    expect(UpstreamAssetUpdater.pluginVersionFromZip(bytes), '1.2.4');
  });

  test('检查核心更新时走镜像通道并识别新版本', () async {
    const assetUrl =
        'https://github.com/ui70/novel-core/releases/download/core-v1.0.210%2B226/fqapi_core-1.0.210+226-android-arm64.so';
    const sumsUrl =
        'https://github.com/ui70/novel-core/releases/download/core-v1.0.210%2B226/SHA256SUMS';
    final client = _FakeClient((url) {
      if (url.contains('gh-proxy.com/https://api.github.com/')) {
        return http.Response(
          jsonEncode([
            {
              'tag_name': 'core-v1.0.210+226',
              'assets': [
                {'name': 'fqapi_core-1.0.210+226-android-arm64.so', 'browser_download_url': assetUrl},
                {'name': 'SHA256SUMS', 'browser_download_url': sumsUrl},
              ],
            },
          ]),
          200,
        );
      }
      if (url == 'https://gh-proxy.com/$sumsUrl') {
        return http.Response(
          'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa *fqapi_core-1.0.210+226-android-arm64.so',
          200,
        );
      }
      if (url.contains('api.github.com/repos/ch6vip/novel-sound')) {
        return http.Response('[]', 200);
      }
      return http.Response('not found', 404);
    });
    final updater = UpstreamAssetUpdater(
      mirrors: const [
        UpstreamMirror('gh-proxy.com', 'https://gh-proxy.com/'),
        UpstreamMirror('直连', ''),
      ],
      httpClient: client,
    );
    final result = await updater.check(
      target: CoreLibraryTarget.androidArm64,
      installedCoreVersion: '1.0.209+225',
    );
    expect(result.candidates.length, 1);
    expect(result.candidates.first.version, '1.0.210+226');
    expect(result.candidates.first.sha256, startsWith('aaaaaaaa'));
    expect(result.mirrorLabel, 'gh-proxy.com');
  });
}
