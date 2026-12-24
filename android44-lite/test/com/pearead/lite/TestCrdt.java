package com.pearead.lite;

/** JVM 单测：验证 Java CRDT 与主程序 Dart sync_document.dart 字节兼容。 */
public class TestCrdt {
    static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    public static void main(String[] args) throws Exception {
        final String actor = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        final String golden =
            "{\"body\":{\"device\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\","
          + "\"document\":{\"records\":{\"s|book|local_abc\":[{\"actor\":"
          + "\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"counter\":1,\"seen\":{},"
          + "\"value\":{\"addedAt\":1700000000000,\"author\":\"作者<&>\","
          + "\"badge\":\"\",\"cover\":\"\",\"ep\":\"\",\"id\":\"local_abc\","
          + "\"kind\":\"book\",\"title\":\"测试小说\"},\"wall\":1700000000000}]},"
          + "\"vector\":{\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\":1}},"
          + "\"format\":\"pearead.multi-device-sync\",\"sequence\":2,\"version\":1},"
          + "\"sha256\":\"5dad6ade8e9a772d84ce165d96c4435925271b43e2ec5aaa918309ea4ffee167\"}";

        // 1. 解码 Dart 生成的 slot（校验 sha256 + 文件名）
        Crdt.Slot decoded = Crdt.Slot.decode(golden, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa.a.json");
        check(decoded.device.equals(actor), "device");
        check(decoded.sequence == 2, "sequence");
        check(decoded.document.vector.get(actor) == 1, "vector");
        check(decoded.document.visible().containsKey("s|book|local_abc"), "visible key");
        String title = (String) decoded.document.visible().get("s|book|local_abc").get("title");
        check("测试小说".equals(title), "title=" + title);

        // 2. 用同样数据重建文档并编码，应与 golden 字节一致
        Crdt.Document doc = new Crdt.Document();
        java.util.Map<String, Object> value = new java.util.LinkedHashMap<String, Object>();
        value.put("id", "local_abc");
        value.put("kind", "book");
        value.put("title", "测试小说");
        value.put("cover", "");
        value.put("author", "作者<&>");
        value.put("badge", "");
        value.put("ep", "");
        value.put("addedAt", 1700000000000L);
        doc.change("s|book|local_abc", value, actor, 1700000000000L);
        Crdt.Slot mine = new Crdt.Slot(actor, 2, doc);
        String mineEncoded = mine.encode();
        check(mineEncoded.equals(golden),
              "encode mismatch:/n MINE=" + mineEncoded + "\n GOLD=" + golden);

        System.out.println("TestCrdt OK: Dart<->Java slot byte-compatible");
    }
}
