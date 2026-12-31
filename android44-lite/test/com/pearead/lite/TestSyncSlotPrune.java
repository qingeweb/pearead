package com.pearead.lite;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** JVM 单测：lite 只读取 2 台设备最新槽，并清理其余历史设备槽（含重复安装残留）。 */
public class TestSyncSlotPrune {
    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    private static String actor(int n) {
        return String.format("%032x", n);
    }

    public static void main(String[] args) {
        String self = actor(1);
        String peer = actor(2);
        Map<String, Long> times = new LinkedHashMap<String, Long>();
        List<String> names = new ArrayList<String>();
        // 13 台设备 × .a/.b 两槽 = 26 槽，对应 JDRead 远端真实情况（反复安装累积旧设备码）
        for (int i = 1; i <= 13; i++) {
            String a = actor(i);
            long t = 1000L + (13 - i) * 1000L; // i=1 最新，i=13 最旧
            String na = a + ".a.json", nb = a + ".b.json";
            names.add(na); times.put(na, t);
            names.add(nb); times.put(nb, t - 10);
        }
        check(names.size() == 26, "expect 26 slots");

        List<String> recent = SyncService.recentSlots(names, times, self);
        check(recent.size() == 2, "recentSlots should keep 2, got " + recent.size());
        check(recent.contains(self + ".a.json"), "recentSlots missing self latest");
        check(recent.contains(peer + ".a.json"), "recentSlots missing peer latest");

        List<String> victims = SyncService.staleSlots(times, self);
        check(victims.size() == 16, "staleSlots should cap 16 per run, got " + victims.size());
        check(!victims.contains(self + ".a.json"), "staleSlots must keep self latest");
        check(!victims.contains(peer + ".a.json"), "staleSlots must keep peer latest");
        check(victims.contains(actor(3) + ".a.json"), "staleSlots must delete old actor slots");

        for (String v : victims) times.remove(v);
        List<String> victims2 = SyncService.staleSlots(times, self);
        check(victims2.size() == 8, "second pass should delete remaining 8, got " + victims2.size());
        for (String v : victims2) times.remove(v);
        check(times.size() == 2, "final should converge to 2 slots, got " + times.size());

        check(SyncService.staleSlots(new LinkedHashMap<String, Long>(), self).isEmpty(),
                "empty times must not delete");
        System.out.println("TestSyncSlotPrune OK");
    }
}
