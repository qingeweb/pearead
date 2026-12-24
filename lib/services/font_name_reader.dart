// 从 TTF / OTF / TTC 的 SFNT name 表读取字体家族名。
// 国文 ROM 内置字体文件名经常是 UUID，直接用文件名给用户看等于乱码。

import 'dart:io';

class FontNameReader {
  const FontNameReader._();

  static Future<String?> read(String path) async {
    try {
      final file = File(path);
      if (!await file.exists()) return null;
      final raf = file.openSync();
      try {
        final head = raf.readSync(16);
        if (head.length < 12) return null;

        var sfntOffset = 0;
        if (_tag(head, 0) == 'ttcf') {
          sfntOffset = _be32(head, 12);
          if (sfntOffset <= 0) return null;
        }

        raf.setPositionSync(sfntOffset);
        final tableHead = raf.readSync(12);
        if (tableHead.length < 12) return null;
        final numTables = _be16(tableHead, 4);
        if (numTables <= 0 || numTables > 512) return null;

        final records = raf.readSync(numTables * 16);
        var nameOffset = -1;
        var nameLength = 0;
        for (var i = 0; i < numTables; i++) {
          final base = i * 16;
          if (_tag(records, base) != 'name') continue;
          nameOffset = _be32(records, base + 8);
          nameLength = _be32(records, base + 12);
          break;
        }
        if (nameOffset < 0 || nameLength < 6) return null;

        final nameStart = sfntOffset + nameOffset;
        raf.setPositionSync(nameStart);
        final nameHead = raf.readSync(6);
        final format = _be16(nameHead, 0);
        final count = _be16(nameHead, 2);
        final stringBase = _be16(nameHead, 4);
        if (format > 1 || count <= 0 || count > 2048) return null;

        final nameRecords = raf.readSync(count * 12);
        final candidates = <_NameCandidate>[];
        for (var i = 0; i < count; i++) {
          final base = i * 12;
          final platform = _be16(nameRecords, base);
          final encoding = _be16(nameRecords, base + 2);
          final language = _be16(nameRecords, base + 4);
          final nameId = _be16(nameRecords, base + 6);
          final length = _be16(nameRecords, base + 8);
          final offset = _be16(nameRecords, base + 10);
          if (length <= 0 || length > 1024) continue;
          if (!_wantedId(nameId)) continue;

          raf.setPositionSync(nameStart + stringBase + offset);
          final bytes = raf.readSync(length);
          final text = _decode(bytes, platform, encoding);
          final clean = _clean(text);
          if (clean.isNotEmpty) {
            candidates.add(
              _NameCandidate(
                text: clean,
                score: _score(nameId, platform, language),
              ),
            );
          }
        }
        if (candidates.isEmpty) return null;
        candidates.sort((a, b) => b.score.compareTo(a.score));
        return candidates.first.text;
      } finally {
        raf.closeSync();
      }
    } catch (_) {
      return null;
    }
  }

  static bool _wantedId(int id) =>
      id == 1 || id == 2 || id == 4 || id == 16 || id == 17;

  static int _score(int nameId, int platform, int language) {
    final idScore = switch (nameId) {
      16 => 100,
      1 => 90,
      4 => 80,
      17 => 70,
      _ => 50,
    };
    final langScore = language == 0x804 || language == 0x404 ? 200 : 0;
    final platformScore = platform == 3 ? 50 : platform == 0 ? 40 : 10;
    return langScore + idScore + platformScore;
  }

  static String _decode(List<int> bytes, int platform, int encoding) {
    if (platform == 3 || platform == 0 || encoding == 1 || encoding == 10) {
      return _utf16Be(bytes);
    }
    return String.fromCharCodes(bytes.where((b) => b >= 0x20 || b == 0));
  }

  static String _utf16Be(List<int> bytes) {
    final units = <int>[];
    var start = 0;
    if (bytes.length >= 2 &&
        ((bytes[0] == 0xfe && bytes[1] == 0xff) ||
            (bytes[0] == 0xff && bytes[1] == 0xfe))) {
      start = 2;
    }
    for (var i = start; i + 1 < bytes.length; i += 2) {
      units.add((bytes[i] << 8) | bytes[i + 1]);
    }
    return String.fromCharCodes(units);
  }

  static String _clean(String value) {
    final cleaned = value
        .split('')
        .where((c) => c.codeUnitAt(0) >= 0x20)
        .join()
        .trim();
    if (cleaned.isEmpty) return '';
    if (RegExp(r'^[0-9a-fA-F-]{16,}$').hasMatch(cleaned)) return '';
    return cleaned;
  }

  static String _tag(List<int> bytes, int offset) => String.fromCharCodes(
    bytes.skip(offset).take(4),
  );

  static int _be16(List<int> bytes, int offset) =>
      (bytes[offset] << 8) | bytes[offset + 1];

  static int _be32(List<int> bytes, int offset) =>
      (bytes[offset] << 24) |
      (bytes[offset + 1] << 16) |
      (bytes[offset + 2] << 8) |
      bytes[offset + 3];
}

class _NameCandidate {
  const _NameCandidate({required this.text, required this.score});

  final String text;
  final int score;
}
