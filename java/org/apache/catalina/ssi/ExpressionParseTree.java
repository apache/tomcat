/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.catalina.ssi;


import java.text.ParseException;
import java.util.LinkedList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.apache.tomcat.util.ExceptionUtils;
import org.apache.tomcat.util.res.StringManager;

/**
 * Represents a parsed expression.
 */
public class ExpressionParseTree {
    private static final StringManager sm = StringManager.getManager(ExpressionParseTree.class);
    /**
     * Contains the current set of completed nodes. This is a workspace for the parser. Needs to be LinkedList since it
     * can contain {@code null}s.
     */
    private final LinkedList<Node> nodeStack = new LinkedList<>();
    /**
     * Contains operator nodes that don't yet have values. This is a workspace for the parser. Needs to be LinkedList
     * since it can contain {@code null}s.
     */
    private final LinkedList<OppNode> oppStack = new LinkedList<>();
    /**
     * Contains the node stack size at the start of each group.
     */
    private final LinkedList<Integer> groupNodeCounts = new LinkedList<>();
    /**
     * The root node after the expression has been parsed.
     */
    private Node root;
    /**
     * The SSIMediator to use when evaluating the expressions.
     */
    private final SSIMediator ssiMediator;


    /**
     * Creates a new parse tree for the specified expression.
     *
     * @param expr        The expression string
     * @param ssiMediator Used to evaluate the expressions
     *
     * @throws ParseException a parsing error occurred
     */
    public ExpressionParseTree(String expr, SSIMediator ssiMediator) throws ParseException {
        this.ssiMediator = ssiMediator;
        parseExpression(expr);
    }


    /**
     * Evaluates the tree and returns true or false. The specified SSIMediator is used to resolve variable references.
     *
     * @return the evaluation result
     *
     * @throws SSIStopProcessingException If an error occurs evaluating the tree
     */
    public boolean evaluateTree() throws SSIStopProcessingException {
        try {
            return root.evaluate();
        } catch (Throwable t) {
            ExceptionUtils.handleThrowable(t);
            throw new SSIStopProcessingException(t);
        }
    }


    /**
     * Pushes a new operator onto the opp stack, resolving existing opps as needed.
     *
     * @param node  The operator node
     * @param index The current tokenizer index, for error reporting
     *
     * @throws ParseException An operator was missing one of its operands
     */
    private void pushOpp(OppNode node, int index) throws ParseException {
        // If node is null then it's just a group marker
        if (node == null) {
            oppStack.addFirst(null);
            groupNodeCounts.addFirst(Integer.valueOf(nodeStack.size()));
            return;
        }
        while (true) {
            if (oppStack.isEmpty()) {
                break;
            }
            OppNode top = oppStack.getFirst();
            // If the top is a spacer then don't pop
            // anything
            if (top == null) {
                break;
            }
            // If the top node has a lower precedence then
            // let it stay
            if (top.getPrecedence() < node.getPrecedence()) {
                break;
            }
            checkOperands(top, index);
            // Remove the top node
            oppStack.removeFirst();
            // Let it fill its branches
            top.popValues(nodeStack);
            // Stick it on the resolved node stack
            nodeStack.addFirst(top);
        }
        // Add the new node to the opp stack
        oppStack.addFirst(node);
    }


    /**
     * Checks that the node stack holds at least the number of operands the given
     * operator needs.
     *
     * @param node  The operator to check the operands for
     * @param index The current tokenizer index, for error reporting
     *
     * @throws ParseException The operator is missing one of its operands
     */
    private void checkOperands(OppNode node, int index) throws ParseException {
        int groupNodeCount = nodeStack.size() - groupNodeCounts.getFirst().intValue();
        if (groupNodeCount < node.getOperandCount()) {
            throw new ParseException(sm.getString("expressionParseTree.missingOperand"), index);
        }
    }


    /**
     * Resolves all pending opp nodes on the stack until the next group marker is reached.
     *
     * @param index The current tokenizer index, for error reporting
     *
     * @throws ParseException An operator was missing one of its operands
     */
    private void resolveGroup(int index) throws ParseException {
        OppNode top;
        while ((top = oppStack.removeFirst()) != null) {
            checkOperands(top, index);
            // Let it fill its branches
            top.popValues(nodeStack);
            // Stick it on the resolved node stack
            nodeStack.addFirst(top);
        }
        groupNodeCounts.removeFirst();
    }


    /**
     * Parses the specified expression into a tree of parse nodes.
     *
     * @param expr The expression to parse
     *
     * @throws ParseException a parsing error occurred
     */
    private void parseExpression(String expr) throws ParseException {
        StringNode currStringNode = null;
        // We cheat a little and start an artificial
        // group right away. It makes finishing easier.
        pushOpp(null, 0);
        ExpressionTokenizer et = new ExpressionTokenizer(expr);
        while (et.hasMoreTokens()) {
            int token = et.nextToken();
            if (token != ExpressionTokenizer.TOKEN_STRING) {
                currStringNode = null;
            }
            switch (token) {
                case ExpressionTokenizer.TOKEN_STRING:
                    if (currStringNode == null) {
                        currStringNode = new StringNode(et.getTokenValue());
                        nodeStack.addFirst(currStringNode);
                    } else {
                        // Add to the existing
                        currStringNode.value.append(' ');
                        currStringNode.value.append(et.getTokenValue());
                    }
                    break;
                case ExpressionTokenizer.TOKEN_AND:
                    pushOpp(new AndNode(), et.getIndex());
                    break;
                case ExpressionTokenizer.TOKEN_OR:
                    pushOpp(new OrNode(), et.getIndex());
                    break;
                case ExpressionTokenizer.TOKEN_NOT:
                    pushOpp(new NotNode(), et.getIndex());
                    break;
                case ExpressionTokenizer.TOKEN_EQ:
                    pushOpp(new EqualNode(), et.getIndex());
                    break;
                case ExpressionTokenizer.TOKEN_NOT_EQ:
                    pushOpp(new NotNode(), et.getIndex());
                    // Sneak the regular node in. They will NOT
                    // be resolved when the next opp comes along.
                    oppStack.addFirst(new EqualNode());
                    break;
                case ExpressionTokenizer.TOKEN_RBRACE:
                    if (groupNodeCounts.size() == 1) {
                        throw new ParseException(sm.getString("expressionParseTree.unmatchedClosingParenthesis"),
                                et.getIndex());
                    }
                    // Closeout the current group
                    resolveGroup(et.getIndex());
                    break;
                case ExpressionTokenizer.TOKEN_LBRACE:
                    // Push a group marker
                    pushOpp(null, et.getIndex());
                    break;
                case ExpressionTokenizer.TOKEN_GE:
                    pushOpp(new NotNode(), et.getIndex());
                    // Similar strategy to NOT_EQ above, except this
                    // is NOT less than
                    oppStack.addFirst(new LessThanNode());
                    break;
                case ExpressionTokenizer.TOKEN_LE:
                    pushOpp(new NotNode(), et.getIndex());
                    // Similar strategy to NOT_EQ above, except this
                    // is NOT greater than
                    oppStack.addFirst(new GreaterThanNode());
                    break;
                case ExpressionTokenizer.TOKEN_GT:
                    pushOpp(new GreaterThanNode(), et.getIndex());
                    break;
                case ExpressionTokenizer.TOKEN_LT:
                    pushOpp(new LessThanNode(), et.getIndex());
                    break;
                case ExpressionTokenizer.TOKEN_END:
                    break;
                case ExpressionTokenizer.TOKEN_ERROR:
                    throw new ParseException(sm.getString("expressionParseTree.unterminatedLiteral"),
                            et.getIndex());
            }
        }
        // Finish off the rest of the opps
        resolveGroup(et.getIndex());
        if (nodeStack.isEmpty()) {
            throw new ParseException(sm.getString("expressionParseTree.noNodes"), et.getIndex());
        }
        if (nodeStack.size() > 1) {
            throw new ParseException(sm.getString("expressionParseTree.extraNodes"), et.getIndex());
        }
        if (!oppStack.isEmpty()) {
            throw new ParseException(sm.getString("expressionParseTree.unusedOpCodes"), et.getIndex());
        }
        root = nodeStack.getFirst();
    }

    /**
     * A node in the expression parse tree.
     */
    private abstract static class Node {
        /**
         * @return {@code true} if the node evaluates to true.
         */
        public abstract boolean evaluate();
    }

    /**
     * A node the represents a String value
     */
    private class StringNode extends Node {
        StringBuilder value;
        String resolved = null;


        StringNode(String value) {
            this.value = new StringBuilder(value);
        }


        /**
         * Resolves any variable references and returns the value string.
         *
         * @return the value string
         */
        public String getValue() {
            if (resolved == null) {
                resolved = ssiMediator.substituteVariables(value.toString());
            }
            return resolved;
        }


        /**
         * Determines if this node was written as a regular expression literal (/.../) in the expression. This is
         * determined from the text of the expression before any variable substitution so that the value of a
         * variable, which may be controlled by the client, can never cause the node to be treated as a regular
         * expression.
         *
         * @return {@code true} if the node was written as a regular expression literal
         */
        boolean isRegularExpression() {
            int len = value.length();
            return len > 1 && value.charAt(0) == '/' && value.charAt(len - 1) == '/';
        }


        /**
         * Returns true if the string is not empty.
         */
        @Override
        public boolean evaluate() {
            return !(getValue().isEmpty());
        }


        @Override
        public String toString() {
            return value.toString();
        }
    }

    private static final int PRECEDENCE_NOT = 5;
    private static final int PRECEDENCE_COMPARE = 4;
    private static final int PRECEDENCE_AND = 2;
    private static final int PRECEDENCE_OR = 1;

    /**
     * A node implementation that represents an operation.
     */
    private abstract static class OppNode extends Node {
        /**
         * The left branch.
         */
        Node left;
        /**
         * The right branch.
         */
        Node right;


        /**
         * @return a precedence level suitable for comparison to other OppNode preference levels.
         */
        public abstract int getPrecedence();


        /**
         * @return the number of operands this operator pops from the node stack, two by default.
         */
        public int getOperandCount() {
            return 2;
        }


        /**
         * Lets the node pop its own branch nodes off the front of the specified list. The default pulls two.
         *
         * @param values The list from which to pop the values
         */
        public void popValues(List<Node> values) {
            right = values.removeFirst();
            left = values.removeFirst();
        }
    }

    private static final class NotNode extends OppNode {
        @Override
        public boolean evaluate() {
            return !left.evaluate();
        }


        @Override
        public int getPrecedence() {
            return PRECEDENCE_NOT;
        }


        @Override
        public int getOperandCount() {
            return 1;
        }


        /**
         * Overridden to pop only one value.
         */
        @Override
        public void popValues(List<Node> values) {
            left = values.removeFirst();
        }


        @Override
        public String toString() {
            return left + " NOT";
        }
    }

    private static final class AndNode extends OppNode {
        @Override
        public boolean evaluate() {
            if (!left.evaluate()) {
                return false;
            }
            return right.evaluate();
        }


        @Override
        public int getPrecedence() {
            return PRECEDENCE_AND;
        }


        @Override
        public String toString() {
            return left + " " + right + " AND";
        }
    }

    private static final class OrNode extends OppNode {
        @Override
        public boolean evaluate() {
            if (left.evaluate()) {
                return true;
            }
            return right.evaluate();
        }


        @Override
        public int getPrecedence() {
            return PRECEDENCE_OR;
        }


        @Override
        public String toString() {
            return left + " " + right + " OR";
        }
    }

    private abstract class CompareNode extends OppNode {
        protected int compareBranches() {
            String val1 = ((StringNode) left).getValue();
            StringNode rightNode = (StringNode) right;
            String val2 = rightNode.getValue();

            int val2Len = val2.length();
            // Only a regular expression written in the expression is treated as one. The decision is not made on the
            // value after variable substitution as that could be controlled by the client.
            if (rightNode.isRegularExpression() && val2Len > 1 && val2.charAt(0) == '/' &&
                    val2.charAt(val2Len - 1) == '/') {
                // Treat as a regular expression
                String expr = val2.substring(1, val2Len - 1);
                ssiMediator.clearMatchGroups();
                try {
                    Pattern pattern = Pattern.compile(expr);
                    // Regular expressions will only ever be used with EqualNode
                    // so return zero for equal and non-zero for not equal
                    Matcher matcher = pattern.matcher(val1);
                    if (matcher.find()) {
                        ssiMediator.populateMatchGroups(matcher);
                        return 0;
                    } else {
                        return -1;
                    }
                } catch (PatternSyntaxException pse) {
                    ssiMediator.log(sm.getString("expressionParseTree.invalidExpression", expr), pse);
                    // Return non-zero (no match) instead of 0 (match)
                    return -1;
                }
            }
            return val1.compareTo(val2);
        }
    }

    private final class EqualNode extends CompareNode {
        @Override
        public boolean evaluate() {
            return (compareBranches() == 0);
        }


        @Override
        public int getPrecedence() {
            return PRECEDENCE_COMPARE;
        }


        @Override
        public String toString() {
            return left + " " + right + " EQ";
        }
    }

    private final class GreaterThanNode extends CompareNode {
        @Override
        public boolean evaluate() {
            return (compareBranches() > 0);
        }


        @Override
        public int getPrecedence() {
            return PRECEDENCE_COMPARE;
        }


        @Override
        public String toString() {
            return left + " " + right + " GT";
        }
    }

    private final class LessThanNode extends CompareNode {
        @Override
        public boolean evaluate() {
            return (compareBranches() < 0);
        }


        @Override
        public int getPrecedence() {
            return PRECEDENCE_COMPARE;
        }


        @Override
        public String toString() {
            return left + " " + right + " LT";
        }
    }
}
