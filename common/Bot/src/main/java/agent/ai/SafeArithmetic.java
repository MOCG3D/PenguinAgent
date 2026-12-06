package agent.ai;

/** Small bounded arithmetic parser for the Agent calculator; never evaluates JVM/JavaScript code. */
public final class SafeArithmetic {
    private static final int MAX_LENGTH = 256;
    private static final int MAX_NODES = 128;
    private static final double MAX_ABS = 1.0e12;

    private SafeArithmetic() { }

    public static double evaluate(String expression) {
        if (expression.length() < 1 || expression.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("Expression length must be 1.." + MAX_LENGTH + " characters");
        }
        Parser parser = new Parser(expression);
        double value = parser.expression();
        parser.space();
        if (!parser.atEnd()) throw new IllegalArgumentException("Unexpected token at position " + parser.position());
        return parser.checked(value);
    }

    private static final class Parser {
        private final String input;
        private int index = 0;
        private int nodes = 0;

        Parser(String input) { this.input = input; }

        boolean atEnd() { return index >= input.length(); }
        int position() { return index; }

        void space() {
            while (!atEnd() && Character.isWhitespace(input.charAt(index))) index++;
        }

        private void node() {
            if (++nodes > MAX_NODES) throw new IllegalArgumentException("Expression is too complex");
        }

        double checked(double value) {
            if (!Double.isFinite(value) || Math.abs(value) > MAX_ABS) {
                throw new IllegalArgumentException("Result is outside the supported range");
            }
            return value == 0.0 ? 0.0 : value;
        }

        private boolean take(char c) {
            space();
            if (!atEnd() && input.charAt(index) == c) { index++; return true; }
            return false;
        }

        double expression() {
            double value = term();
            while (true) {
                char op;
                if (take('+')) op = '+';
                else if (take('-')) op = '-';
                else return checked(value);
                node();
                double right = term();
                value = checked(op == '+' ? value + right : value - right);
            }
        }

        private double term() {
            double value = unary();
            while (true) {
                char op;
                if (take('*')) op = '*';
                else if (take('/')) op = '/';
                else if (take('%')) op = '%';
                else return checked(value);
                node();
                double right = unary();
                if (op == '/' || op == '%') {
                    if (right == 0.0) throw new IllegalArgumentException("Division by zero");
                }
                value = checked(op == '*' ? value * right : op == '/' ? value / right : value % right);
            }
        }

        private double unary() {
            if (take('+')) { node(); return unary(); }
            if (take('-')) { node(); return checked(-unary()); }
            return power();
        }

        private double power() {
            double value = primary();
            if (take('^')) {
                node();
                double exponent = unary();
                if (Math.floor(exponent) != exponent || Math.abs(exponent) > 12.0) {
                    throw new IllegalArgumentException("Exponent must be an integer between -12 and 12");
                }
                value = checked(Math.pow(value, (int) exponent));
            }
            return value;
        }

        private double primary() {
            space();
            if (take('(')) {
                node();
                double value = expression();
                if (!take(')')) throw new IllegalArgumentException("Missing closing parenthesis");
                return value;
            }
            space();
            int start = index;
            while (!atEnd() && (Character.isDigit(input.charAt(index)) || input.charAt(index) == '.')) index++;
            if (!atEnd() && (input.charAt(index) == 'e' || input.charAt(index) == 'E')) {
                index++;
                if (!atEnd() && (input.charAt(index) == '+' || input.charAt(index) == '-')) index++;
                int expStart = index;
                while (!atEnd() && Character.isDigit(input.charAt(index))) index++;
                if (index <= expStart) throw new IllegalArgumentException("Malformed exponent");
            }
            if (index <= start) throw new IllegalArgumentException("Expected a number at position " + start);
            node();
            String raw = input.substring(start, index);
            int dots = 0;
            for (int i = 0; i < raw.length(); i++) if (raw.charAt(i) == '.') dots++;
            if (dots > 1) throw new IllegalArgumentException("Malformed number");
            try {
                return checked(Double.parseDouble(raw));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid number");
            }
        }
    }
}
