package com.noshy.seshat.core;

import java.util.ArrayList;
import java.util.List;

/** Result of a read-only analysis pass. Portable: no Android types. */
public class Report {
    public int pages;
    public long fileSize;
    public boolean mixedSizes;
    public String pageSizeLabel = "";
    public boolean a4;
    /** pages whose size is not the dominant one: "5 · A5 148×210 مم" */
    public List<String> oddPageSizes = new ArrayList<>();
    public boolean hasTextLayer;
    public int words;
    public int pagesWithText;
    public boolean marginsKnown;
    public float marginLeftMm, marginRightMm, marginTopMm, marginBottomMm;
    public boolean encrypted;
    public String error;
    public List<Element> elements = new ArrayList<>();

    public static class Element {
        public String kind;
        public String label;
        public int pages;
        public String method;
        public boolean removable;

        public Element(String kind, String label, int pages, String method, boolean removable) {
            this.kind = kind; this.label = label; this.pages = pages;
            this.method = method; this.removable = removable;
        }
    }

    public Element find(String kind) {
        for (Element e : elements) if (e.kind.equals(kind)) return e;
        return null;
    }

    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                default: b.append(c);
            }
        }
        return b.toString();
    }

    public String toJson() {
        StringBuilder b = new StringBuilder();
        b.append("{");
        b.append("\"pages\":").append(pages).append(",");
        b.append("\"fileSize\":").append(fileSize).append(",");
        b.append("\"mixedSizes\":").append(mixedSizes).append(",");
        b.append("\"pageSize\":\"").append(esc(pageSizeLabel)).append("\",");
        b.append("\"hasTextLayer\":").append(hasTextLayer).append(",");
        b.append("\"words\":").append(words).append(",");
        b.append("\"pagesWithText\":").append(pagesWithText).append(",");
        b.append("\"marginsKnown\":").append(marginsKnown).append(",");
        b.append("\"margins\":[").append(marginLeftMm).append(",").append(marginRightMm)
                .append(",").append(marginTopMm).append(",").append(marginBottomMm).append("],");
        b.append("\"encrypted\":").append(encrypted).append(",");
        b.append("\"error\":\"").append(esc(error)).append("\",");
        b.append("\"elements\":[");
        for (int i = 0; i < elements.size(); i++) {
            Element e = elements.get(i);
            if (i > 0) b.append(",");
            b.append("{\"kind\":\"").append(esc(e.kind)).append("\",\"label\":\"").append(esc(e.label))
                    .append("\",\"pages\":").append(e.pages).append(",\"method\":\"").append(esc(e.method))
                    .append("\",\"removable\":").append(e.removable).append("}");
        }
        b.append("]}");
        return b.toString();
    }
}
