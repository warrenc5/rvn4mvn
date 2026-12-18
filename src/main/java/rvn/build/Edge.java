package rvn.build;

import java.nio.file.Path;

/**
 * jgrapht edge. Extends {@link org.jgrapht.graph.DefaultEdge} so the graph
 * manages the endpoints intrusively (source/target). Edges compare by identity,
 * as jgrapht expects - the previous field based equals/hashCode collapsed every
 * factory created edge (null nvv fields) into a single entry, leaving the
 * topological order degenerate.
 *
 * @author wozza
 */
public class Edge<T> extends org.jgrapht.graph.DefaultEdge {

    public T nvv1;
    public T nvv2;
    public Path path;
    public boolean leaf;

    public Edge(T nvv1) {
        this.nvv1 = nvv1;
        this.leaf = true;
    }

    public Edge(T nvv1, T nvv2) {
        this.nvv1 = nvv1;
        this.nvv2 = nvv2;
        if (nvv1 == nvv2) {
            this.leaf = true;
        }
    }

    public Edge() {
    }
}