package com.noshy.seshat.core;

import java.util.ArrayList;
import java.util.List;

/** What the analysis found, in a form the cleaner can act on. No Android types. */
public class Plan {
    /** {pageIndex, x, y, w, h, kindCode} in PDF user space; kindCode 0 header, 1 footer, 2 watermark. */
    public List<float[]> rects = new ArrayList<>();
    /** {pageIndex, resourceName} for repeated small images. */
    public List<Object[]> logos = new ArrayList<>();
    /** page indexes carrying link annotations. */
    public List<Integer> linkPages = new ArrayList<>();
    /** optional content group names. */
    public List<String> layers = new ArrayList<>();
}
