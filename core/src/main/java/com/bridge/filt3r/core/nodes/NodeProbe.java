package com.bridge.filt3r.core.nodes;

import java.io.IOException;


/** Checks whether a node itself works, independent of the user's chosen DNS resolver. */
public interface NodeProbe {

    boolean works(Node node);

    /**
     * @return ms until the answer arrived
     * @throws IOException if the node does not work
     */
    long test(Node node) throws IOException;
}
