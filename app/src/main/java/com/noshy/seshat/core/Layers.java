package com.noshy.seshat.core;

import com.tom_roush.pdfbox.contentstream.operator.Operator;
import com.tom_roush.pdfbox.cos.COSArray;
import com.tom_roush.pdfbox.cos.COSBase;
import com.tom_roush.pdfbox.cos.COSDictionary;
import com.tom_roush.pdfbox.cos.COSName;
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser;
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.PDResources;
import com.tom_roush.pdfbox.pdmodel.common.PDStream;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * Deleting an optional-content layer for real, the way Acrobat and pdf-unstamper do it: the marked
 * content that belongs to the layer is taken out of the page stream, the layer object itself is
 * removed from the catalogue, and its name is dropped from the page resources.
 *
 * Switching a layer "off" (the default-off flag) leaves the drawing in the file and every other
 * reader can turn it back on, so that is not what this does.
 */
public final class Layers {

    private static final COSName OC_PROPERTIES = COSName.getPDFName("OCProperties");
    private static final COSName OCGS = COSName.getPDFName("OCGs");
    private static final COSName D = COSName.getPDFName("D");

    public static final class Result {
        /** layer objects removed from the catalogue */
        public int ocgs;
        /** marked-content blocks cut out of the page streams */
        public int blocks;
        /** pages whose content stream changed */
        public int pages;
    }

    private Layers() {}

    /** The layer names the file carries, in catalogue order. */
    public static List<String> names(PDDocument doc) {
        List<String> out = new ArrayList<String>();
        COSArray ocgs = ocgArray(doc);
        if (ocgs == null) return out;
        for (int i = 0; i < ocgs.size(); i++) {
            COSBase b = ocgs.getObject(i);
            if (!(b instanceof COSDictionary)) continue;
            String n = ((COSDictionary) b).getString(COSName.NAME);
            if (n != null && n.length() > 0) out.add(n);
        }
        return out;
    }

    /**
     * Takes the named layers out of the document. An empty [wanted] means every layer.
     * The document is changed in place; the caller saves it.
     */
    public static Result delete(PDDocument doc, Set<String> wanted) throws IOException {
        Result res = new Result();
        COSDictionary catalog = doc.getDocumentCatalog().getCOSObject();
        COSDictionary ocp = asDict(catalog.getDictionaryObject(OC_PROPERTIES));
        COSArray ocgs = ocgArray(doc);
        if (ocp == null || ocgs == null) return res;

        List<COSDictionary> targets = new ArrayList<COSDictionary>();
        for (int i = 0; i < ocgs.size(); i++) {
            COSBase b = ocgs.getObject(i);
            if (!(b instanceof COSDictionary)) continue;
            COSDictionary d = (COSDictionary) b;
            String n = d.getString(COSName.NAME);
            if (n == null) continue;
            if (wanted == null || wanted.isEmpty() || wanted.contains(n)) targets.add(d);
        }
        if (targets.isEmpty()) return res;

        for (PDPage page : doc.getPages()) {
            PDResources resources = page.getResources();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            ContentStreamWriter writer = new ContentStreamWriter(bytes);
            int blocks = 0;
            boolean any = false;
            for (Iterator<PDStream> it = page.getContentStreams(); it.hasNext(); ) {
                PDStream stream = it.next();
                PDFStreamParser parser = new PDFStreamParser(stream);
                parser.parse();
                int cut = strip(parser.getTokens(), resources, targets, writer);
                if (cut > 0) {
                    blocks += cut;
                    any = true;
                }
            }
            if (any) {
                PDStream fresh = new PDStream(doc, new ByteArrayInputStream(bytes.toByteArray()));
                fresh.addCompression();
                page.setContents(fresh);
                res.pages++;
                res.blocks += blocks;
            }
            dropProperties(resources, targets);
        }

        // the layer objects themselves: out of the catalogue, out of the on/off and order lists
        COSArray kept = new COSArray();
        for (int i = 0; i < ocgs.size(); i++) {
            COSBase b = ocgs.getObject(i);
            if (!isTarget(b, targets)) kept.add(b);
        }
        ocp.setItem(OCGS, kept);
        res.ocgs = targets.size();

        COSDictionary d = asDict(ocp.getDictionaryObject(D));
        if (d != null) {
            for (COSName key : new COSName[]{COSName.OFF, COSName.ORDER}) {
                COSBase v = d.getDictionaryObject(key);
                if (!(v instanceof COSArray)) continue;
                COSArray arr = (COSArray) v;
                COSArray keep = new COSArray();
                for (int i = 0; i < arr.size(); i++) {
                    COSBase b = arr.getObject(i);
                    if (!isTarget(b, targets)) keep.add(b);
                }
                d.setItem(key, keep);
            }
        }
        if (kept.size() == 0) catalog.removeItem(OC_PROPERTIES);
        return res;
    }

    /**
     * The structural check after a delete: how many traces of these layer names are left in the
     * file. Zero means the layer is not in the file any more, not merely switched off.
     */
    public static int remaining(PDDocument doc, Set<String> names) throws IOException {
        int left = 0;
        COSArray ocgs = ocgArray(doc);
        if (ocgs != null) {
            for (int i = 0; i < ocgs.size(); i++) {
                COSBase b = ocgs.getObject(i);
                if (!(b instanceof COSDictionary)) continue;
                String n = ((COSDictionary) b).getString(COSName.NAME);
                if (n != null && (names == null || names.isEmpty() || names.contains(n))) left++;
            }
        }
        for (PDPage page : doc.getPages()) {
            PDResources resources = page.getResources();
            for (Iterator<PDStream> it = page.getContentStreams(); it.hasNext(); ) {
                PDStream stream = it.next();
                PDFStreamParser parser = new PDFStreamParser(stream);
                parser.parse();
                List<Object> pending = new ArrayList<Object>();
                for (Object t : parser.getTokens()) {
                    if (!(t instanceof Operator)) { pending.add(t); continue; }
                    String op = ((Operator) t).getName();
                    if ("BDC".equals(op) && namesHit(pending, resources, names)) left++;
                    pending.clear();
                }
            }
        }
        return left;
    }

    // ---------- internals ----------

    private static COSArray ocgArray(PDDocument doc) {
        COSDictionary catalog = doc.getDocumentCatalog().getCOSObject();
        COSDictionary ocp = asDict(catalog.getDictionaryObject(OC_PROPERTIES));
        if (ocp == null) return null;
        COSBase v = ocp.getDictionaryObject(OCGS);
        return v instanceof COSArray ? (COSArray) v : null;
    }

    /** Writes every token except the marked-content blocks that belong to a target layer. */
    private static int strip(List<Object> tokens, PDResources resources, List<COSDictionary> targets,
                             ContentStreamWriter writer) throws IOException {
        List<Object> pending = new ArrayList<Object>();
        ArrayDeque<Boolean> skipping = new ArrayDeque<Boolean>();
        skipping.push(Boolean.FALSE);
        int blocks = 0;
        for (Object t : tokens) {
            if (!(t instanceof Operator)) {
                pending.add(t);
                continue;
            }
            String op = ((Operator) t).getName();
            if ("BDC".equals(op) || "BMC".equals(op)) {
                boolean hit = "BDC".equals(op) && hits(pending, resources, targets);
                boolean outer = skipping.peek().booleanValue();
                if (hit && !outer) blocks++;
                if (!outer) {
                    for (Object o : pending) if (o instanceof COSBase) writer.writeToken((COSBase) o);
                    writer.writeToken((Operator) t);
                }
                pending.clear();
                skipping.push(Boolean.valueOf(outer || hit));
                continue;
            }
            if ("EMC".equals(op)) {
                boolean skip = skipping.pop().booleanValue();
                if (!skipping.peek().booleanValue() && !skip) writer.writeToken((Operator) t);
                pending.clear();
                continue;
            }
            if (!skipping.peek().booleanValue()) {
                for (Object o : pending) if (o instanceof COSBase) writer.writeToken((COSBase) o);
                writer.writeToken((Operator) t);
            }
            pending.clear();
        }
        if (!skipping.peek().booleanValue()) {
            for (Object o : pending) if (o instanceof COSBase) writer.writeToken((COSBase) o);
        }
        return blocks;
    }

    /** Does this BDC's property operand point at one of the target layers? */
    private static boolean hits(List<Object> operands, PDResources resources, List<COSDictionary> targets) {
        if (operands.size() < 2) return false;
        if (!(operands.get(0) instanceof COSName)) return false;
        if (!COSName.OC.equals(operands.get(0))) return false;
        COSDictionary props = properties(resources);
        Object second = operands.get(1);
        if (second instanceof COSName && props != null) {
            return isTarget(props.getDictionaryObject((COSName) second), targets);
        }
        if (second instanceof COSDictionary) return isTarget((COSBase) second, targets);
        return false;
    }

    private static boolean namesHit(List<Object> operands, PDResources resources, Set<String> names) {
        if (operands.size() < 2 || !COSName.OC.equals(operands.get(0))) return false;
        COSDictionary props = properties(resources);
        Object second = operands.get(1);
        COSDictionary d = null;
        if (second instanceof COSName && props != null) d = asDict(props.getDictionaryObject((COSName) second));
        else if (second instanceof COSDictionary) d = (COSDictionary) second;
        if (d == null) return false;
        String n = d.getString(COSName.NAME);
        return n != null && (names == null || names.isEmpty() || names.contains(n));
    }

    private static COSDictionary properties(PDResources resources) {
        if (resources == null) return null;
        return asDict(resources.getCOSObject().getDictionaryObject(COSName.PROPERTIES));
    }

    private static void dropProperties(PDResources resources, List<COSDictionary> targets) {
        COSDictionary props = properties(resources);
        if (props == null) return;
        List<COSName> kill = new ArrayList<COSName>();
        for (COSName key : props.keySet()) {
            if (isTarget(props.getDictionaryObject(key), targets)) kill.add(key);
        }
        for (COSName key : kill) props.removeItem(key);
    }

    private static boolean isTarget(COSBase b, List<COSDictionary> targets) {
        COSDictionary d = asDict(b);
        if (d == null) return false;
        for (COSDictionary t : targets) if (t == d) return true;
        // the same layer can arrive as a copy of the dictionary: fall back to its name
        String n = d.getString(COSName.NAME);
        if (n == null) return false;
        for (COSDictionary t : targets) if (n.equals(t.getString(COSName.NAME))) return true;
        return false;
    }

    private static COSDictionary asDict(COSBase b) {
        if (b instanceof COSDictionary) return (COSDictionary) b;
        return null;
    }
}
