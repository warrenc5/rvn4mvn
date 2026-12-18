import org.jgrapht.graph.DefaultDirectedGraph;
import org.jgrapht.graph.DefaultEdge;
import org.jgrapht.traverse.TopologicalOrderIterator;
import java.util.ArrayList;
import java.util.List;

public class JgraphtOrder {
    public static void main(String[] args) {
        DefaultDirectedGraph<String, DefaultEdge> g = new DefaultDirectedGraph<>(DefaultEdge.class);
        g.addVertex("dep");
        g.addVertex("dependent");
        g.addVertex("parentPom");
        g.addVertex("child");
        // dependency edge: dep -> dependent
        g.addEdge("dep", "dependent");
        // parent edge: child -> parentPom
        g.addEdge("child", "parentPom");
        List<String> order = new ArrayList<>();
        new TopologicalOrderIterator<>(g).forEachRemaining(order::add);
        System.out.println("edge dep->dependent, child->parentPom gives: " + order);
    }
}