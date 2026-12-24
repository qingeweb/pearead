import 'dart:convert';
import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:pearead/services/lanzou_update_checker.dart';

class _FakeLanzouClient extends http.BaseClient {
  _FakeLanzouClient(this.files, {this.dynamicVars = false});

  final List<Map<String, dynamic>> files;
  final bool dynamicVars;
  String? postedPassword;

  String get _page => dynamicVars
      ? '''
  <script>
  var ibjqg5 = '1798126740';
  var _hi2hy = 'test-signature';
  </script>
  <script>
  ajaxfolder.php?file=14483888 'uid':'958161', 'puid':'CTAHZVw5BGEJaQNkUSgGNgdq'
  't':ibjqg5, 'k':_hi2hy
  </script>
  '''
      : '''
  <script>
  var ibhlad = '1798121735';
  var _hfxc6 = 'test-signature';
  </script>
  <script>
  ajaxfolder.php?file=14483888 'uid':'958161', 'puid':'CTAHZVw5BGEJaQNkUSgGNgdq'
  't':ibhlad, 'k':_hfxc6
  </script>
  ''';

  @override
  Future<http.StreamedResponse> send(http.BaseRequest request) async {
    if (request.method == 'POST') {
      final body = (request as http.Request).bodyFields;
      postedPassword = body['pwd'];
      return http.StreamedResponse(
        Stream.value(
          utf8.encode(jsonEncode({'zt': 1, 'info': 'sucess', 'text': files})),
        ),
        200,
        headers: {'content-type': 'application/json; charset=utf-8'},
      );
    }
    return http.StreamedResponse(
      Stream.value(Uint8List.fromList(utf8.encode(_page))),
      200,
    );
  }
}

void main() {
  test('parses folder listing with rotated t/k variable names', () async {
    final client = _FakeLanzouClient([
      {
        'id': 'iIJ8A4koi81g',
        'name_all': '梨子阅读-1.0.247-arm64.apk',
        'size': '30.5 M',
      },
      {
        'id': 'if8vk4koi7ji',
        'name_all': '梨子阅读-0.29.19-lite.apk',
        'size': '3.2 M',
      },
    ], dynamicVars: true);
    final files = await LanzouUpdateChecker.fetchFiles(client: client);
    expect(client.postedPassword, LanzouUpdateChecker.password);
    expect(files.length, 2);
    expect(files.first.url, 'https://xiuku.lanzoue.com/iIJ8A4koi81g');
    expect(files.first.version, '1.0.247');
  });

  test('reports update only when cloud version is newer than current', () async {
    final client = _FakeLanzouClient([
      {
        'id': 'iIJ8A4koi81g',
        'name_all': '梨子阅读-1.0.247-arm64.apk',
        'size': '30.5 M',
      },
      {
        'id': 'iNEWVERSION',
        'name_all': '梨子阅读-1.0.253-arm64.apk',
        'size': '30.6 M',
      },
      {
        'id': 'if8vk4koi7ji',
        'name_all': '梨子阅读-0.29.19-lite.apk',
        'size': '3.2 M',
      },
    ]);
    final older = await LanzouUpdateChecker.check(
      currentVersion: '1.0.252',
      client: client,
    );
    expect(older.hasUpdate, isTrue);
    expect(older.mainApk?.version, '1.0.253');
    expect(older.mainApk?.url, 'https://xiuku.lanzoue.com/iNEWVERSION');

    final same = await LanzouUpdateChecker.check(
      currentVersion: '1.0.253',
      client: client,
    );
    expect(same.hasUpdate, isFalse);
  });

  test('picks arm64 / armv7 / lite APK strictly by variant with mixed old versions', () async {
    final client = _FakeLanzouClient([
      {'id': 'iMAIN253', 'name_all': '梨子阅读-1.0.253-arm64.apk', 'size': '30.6 M'},
      {'id': 'iMAIN254V7', 'name_all': '梨子阅读-1.0.254-armv7.apk', 'size': '29.8 M'},
      {'id': 'iMAIN254', 'name_all': '梨子阅读-1.0.254-arm64.apk', 'size': '30.6 M'},
      {'id': 'iLITE19', 'name_all': '梨子阅读-0.29.19-lite.apk', 'size': '3.2 M'},
      {'id': 'iLITE20', 'name_all': '梨子阅读-0.29.20-lite.apk', 'size': '3.3 M'},
    ]);
    final arm64 = await LanzouUpdateChecker.check(
      currentVersion: '1.0.253',
      variant: UpdateVariant.arm64,
      client: client,
    );
    expect(arm64.targetApk?.id, 'iMAIN254');
    expect(arm64.hasUpdate, isTrue);

    final armv7 = await LanzouUpdateChecker.check(
      currentVersion: '1.0.254',
      variant: UpdateVariant.armv7,
      client: client,
    );
    expect(armv7.targetApk?.id, 'iMAIN254V7');
    expect(armv7.hasUpdate, isFalse);

    final lite = await LanzouUpdateChecker.check(
      currentVersion: '0.29.19',
      isLite: true,
      client: client,
    );
    expect(lite.isLite, isTrue);
    expect(lite.variantLabel, 'lite版');
    expect(lite.targetApk?.id, 'iLITE20');
    expect(lite.targetApk?.url, 'https://xiuku.lanzoue.com/iLITE20');
    expect(lite.hasUpdate, isTrue);
  });

  test('solves acw_sc__v2 challenge without a WebView', () {
    const arg1 = '363F92F887BD3F57FD4E2B7DB594232243B2FBCA';
    expect(
      LanzouUpdateChecker.solveAcwChallenge("var arg1='$arg1';"),
      '6b2d505b78c7c9b1b53eccbbc2260affdeb43ca7',
    );
    expect(LanzouUpdateChecker.solveAcwChallenge('<html>no challenge</html>'), isNull);
  });

  test('recognizes .zip packaged APKs and restores .apk install name', () async {
    final client = _FakeLanzouClient([
      {'id': 'iMAIN261', 'name_all': '梨子阅读-1.0.261-arm64.zip', 'size': '30.5 M'},
      {'id': 'iLITE27', 'name_all': '梨子阅读-0.29.27-lite.zip', 'size': '3.3 M'},
    ]);
    final files = await LanzouUpdateChecker.fetchFiles(client: client);
    expect(files, hasLength(2));
    expect(files.first.installName, '梨子阅读-1.0.261-arm64.apk');
    final arm64 = await LanzouUpdateChecker.check(
      currentVersion: '1.0.260',
      variant: UpdateVariant.arm64,
      client: client,
    );
    expect(arm64.targetApk?.id, 'iMAIN261');
    expect(arm64.hasUpdate, isTrue);
    final lite = await LanzouUpdateChecker.check(
      currentVersion: '0.29.26',
      isLite: true,
      client: client,
    );
    expect(lite.targetApk?.id, 'iLITE27');
    expect(lite.targetApk?.installName, '梨子阅读-0.29.27-lite.apk');
  });

  test('resolves desktop iframe direct APK url without landing probe', () async {
    final client = _FakeDownloadClient();
    final file = LanzouFile(
      id: 'iFILE',
      name: '梨子阅读-1.0.261-arm64.apk',
      size: '30.5 M',
      version: '1.0.261',
    );
    final candidates = await LanzouUpdateChecker.resolveDownloadCandidates(
      file,
      client: client,
    );
    expect(candidates, [
      'https://developer2oss.lanzouc.com:661/file/?TOKEN&toolsdown',
      'https://slss.lanzb.com/file/?TOKEN&toolsdown',
    ]);
    expect(client.requests, hasLength(3));
    expect(client.userAgents, everyElement(LanzouUpdateChecker.desktopUa));
  });
}

class _FakeDownloadClient extends http.BaseClient {
  final List<String> requests = [];
  final List<String?> userAgents = [];

  @override
  Future<http.StreamedResponse> send(http.BaseRequest request) async {
    requests.add(request.url.toString());
    userAgents.add(request.headers['User-Agent']);
    String payload;
    if (request.method == 'POST') {
      payload = jsonEncode({
        'zt': 1,
        'dom': 'https://slss.lanzb.com',
        'url': '?TOKEN',
      });
    } else if (request.url.path.endsWith('/iFILE')) {
      payload = "<script>var fid = 338849547;</script>"
          '<iframe src="/fn?abc"></iframe>';
    } else {
      payload = "var ajaxdata = 'KEY'; var wp_sign = 'SIGN';"
          " 'websignkey':ajaxdata, 'sign':wp_sign";
    }
    return http.StreamedResponse(
      Stream.value(utf8.encode(payload)),
      200,
    );
  }
}
