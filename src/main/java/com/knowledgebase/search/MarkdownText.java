package com.knowledgebase.search;

import java.util.List;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.Block;
import org.commonmark.node.Code;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Node;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;
import org.springframework.stereotype.Component;

@Component
public class MarkdownText {
    private final Parser parser = Parser.builder().extensions(List.of(TablesExtension.create())).build();

    public String extract(String markdown) {
        Node root = parser.parse(markdown);
        StringBuilder text = new StringBuilder();
        Node node = root.getFirstChild();
        while (node != null) {
            if (isBoundary(node)) {
                separate(text);
            }
            switch (node) {
                case Text literal -> text.append(literal.getLiteral());
                case Code literal -> text.append(literal.getLiteral());
                case FencedCodeBlock literal -> text.append(literal.getLiteral());
                case IndentedCodeBlock literal -> text.append(literal.getLiteral());
                case SoftLineBreak ignored -> separate(text);
                case HardLineBreak ignored -> separate(text);
                default -> { }
            }
            if (node.getFirstChild() != null) {
                node = node.getFirstChild();
                continue;
            }
            while (node != root) {
                if (isBoundary(node)) {
                    separate(text);
                }
                if (node.getNext() != null) {
                    break;
                }
                node = node.getParent();
            }
            node = node.getNext();
        }
        return text.toString().strip();
    }

    private static boolean isBoundary(Node node) {
        return node instanceof Block || node instanceof TableCell;
    }

    private static void separate(StringBuilder text) {
        if (!text.isEmpty() && !Character.isWhitespace(text.charAt(text.length() - 1))) {
            text.append(' ');
        }
    }
}
