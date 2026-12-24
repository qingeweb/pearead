import 'dart:async';
import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:pearead/services/api_client.dart';
import 'package:pearead/services/app_log.dart';

void main() {
  test('书架批量 detail 请求在 2 秒窗口内聚合为单条日志', () async {
    final transport = MockClient(
      (_) async => http.Response.bytes(
        utf8.encode(jsonEncode({'code': 0, 'data': {}})),
        200,
      ),
    );
    addTearDown(transport.close);
    final api = ApiClient(
      client: transport,
      baseUrl: 'http://localhost:9000',
    );
    AppLog.instance.clear();
    await Future.wait(
      [for (var i = 0; i < 25; i++) api.detail('${1000 + i}')],
    );
    await pumpEventQueue();
    final logs = AppLog.instance.entries
        .where((entry) => entry.tag == 'api')
        .map((entry) => entry.message)
        .toList();
    expect(logs.length, lessThanOrEqualTo(2));
    expect(logs.first, contains('GET /api/v1/books/{id}/detail 200'));
    expect(logs.last, contains('merged='));
  });
}
