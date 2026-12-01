package com.kltyton.bedrockruntime.model.bedrock;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import com.kltyton.bedrockruntime.internal.mochafloats.parser.MolangParser;
import com.kltyton.bedrockruntime.internal.mochafloats.parser.ParserDialect;
import com.kltyton.bedrockruntime.internal.mochafloats.parser.ast.AccessExpression;
import com.kltyton.bedrockruntime.internal.mochafloats.parser.ast.BinaryExpression;
import com.kltyton.bedrockruntime.internal.mochafloats.parser.ast.CallExpression;
import com.kltyton.bedrockruntime.internal.mochafloats.parser.ast.Expression;
import com.kltyton.bedrockruntime.internal.mochafloats.parser.ast.FloatExpression;
import com.kltyton.bedrockruntime.internal.mochafloats.parser.ast.IdentifierExpression;
import com.kltyton.bedrockruntime.internal.mochafloats.parser.ast.TernaryConditionalExpression;
import com.kltyton.bedrockruntime.internal.mochafloats.parser.ast.UnaryExpression;
import com.kltyton.bedrockruntime.internal.mochafloats.runtime.ContextualScope;
import com.kltyton.bedrockruntime.internal.mochafloats.runtime.ExecutionContext;
import com.kltyton.bedrockruntime.internal.mochafloats.runtime.ExpressionInterpreter;
import com.kltyton.bedrockruntime.internal.mochafloats.runtime.value.NumberValue;
import com.kltyton.bedrockruntime.internal.mochafloats.runtime.value.ObjectProperty;
import com.kltyton.bedrockruntime.internal.mochafloats.runtime.value.ObjectValue;
import com.kltyton.bedrockruntime.internal.mochafloats.runtime.value.Value;

/**
 * Pure-Java compiled Bedrock Molang expression powered by embedded {@code mochafloats},
 * safe for dedicated servers and client animation threads alike.
 */
public final class BedrockMolangExpression {
    public static final BedrockMolangExpression ZERO = constant(0.0);
    public static final BedrockMolangExpression ONE = constant(1.0);

    private static final ParserDialect DIALECT = new ParserDialect(false, false);

    private final boolean constant;
    private final double constantValue;
    private final String source;
    private final List<Expression> expressions;
    private final boolean complex;
    private final FastNode fastNode;

    @FunctionalInterface
    private interface FastNode {
        double eval(BedrockMolangContext ctx);
    }

    private BedrockMolangExpression(boolean constant, double constantValue, String source,
                                    List<Expression> expressions, boolean complex, FastNode fastNode) {
        this.constant = constant;
        this.constantValue = constantValue;
        this.source = source;
        this.expressions = expressions;
        this.complex = complex;
        this.fastNode = fastNode;
    }

    public static BedrockMolangExpression constant(double value) {
        double safe = Double.isFinite(value) ? value : 0.0;
        return new BedrockMolangExpression(true, safe, Double.toString(safe), List.of(), false, null);
    }

    public static BedrockMolangExpression compile(String source) {
        Objects.requireNonNull(source, "source");
        String trimmed = source.trim();
        if (trimmed.isEmpty()) {
            return ZERO;
        }
        try {
            double numeric = Double.parseDouble(trimmed);
            if (Double.isFinite(numeric)) {
                return constant(numeric);
            }
        } catch (NumberFormatException ignored) {
            // Expression contains Molang syntax.
        }
        return MolangExpressionCache.getOrCompile(trimmed, BedrockMolangExpression::compileUncached);
    }

    private static BedrockMolangExpression compileUncached(String trimmed) {
        String lower = lowercaseOutsideQuotes(trimmed);
        List<Expression> parsed;
        try {
            parsed = List.copyOf(MolangParser.parseAll(lower, DIALECT));
        } catch (IOException exception) {
            throw new UncheckedIOException("Failed to parse Bedrock Molang expression: " + trimmed, exception);
        }
        if (parsed.isEmpty()) {
            return ZERO;
        }
        boolean isComplex = parsed.size() > 1 || lower.contains("return ");
        if (!isComplex && parsed.size() == 1) {
            Expression root = parsed.get(0);
            Double folded = tryFoldConstant(root);
            if (folded != null) {
                double safe = Double.isFinite(folded) ? folded : 0.0;
                return new BedrockMolangExpression(true, safe, trimmed, List.of(), false, null);
            }
            FastNode fast = compileFastNode(root);
            if (fast != null) {
                return new BedrockMolangExpression(false, 0.0, trimmed, parsed, false, fast);
            }
        }
        return new BedrockMolangExpression(false, 0.0, trimmed, parsed, isComplex, null);
    }

    public boolean isConstant() {
        return constant;
    }

    public double constantValue() {
        return constantValue;
    }

    public String source() {
        return source;
    }

    public double evaluate(BedrockMolangContext context) {
        if (constant) {
            return constantValue;
        }
        if (fastNode != null) {
            double v = fastNode.eval(context == null ? EMPTY_CONTEXT : context);
            return Double.isFinite(v) ? v : 0.0;
        }
        BedrockMolangContext effective = context == null ? new BedrockMolangContext() : context;
        AnimationMolangScope scope = new AnimationMolangScope();
        ExpressionInterpreter<BedrockMolangContext> interpreter = new ExpressionInterpreter<>(effective, scope);
        Value value = interpreter.evaluateScript(expressions, complex);
        if (value == null) {
            return 0.0;
        }
        double number = value.getAsNumber();
        return Double.isFinite(number) ? number : 0.0;
    }

    private static final BedrockMolangContext EMPTY_CONTEXT = new BedrockMolangContext();

    private static Double tryFoldConstant(Expression expr) {
        if (expr instanceof FloatExpression f) {
            return (double) f.value();
        }
        if (expr instanceof IdentifierExpression id) {
            String lower = id.name().toLowerCase(Locale.ROOT);
            if ("true".equals(lower)) return 1.0;
            if ("false".equals(lower)) return 0.0;
            return null;
        }
        if (expr instanceof AccessExpression access) {
            String path = AnimationMolangScope.extractPath(access);
            if (path != null && "math.pi".equals(AnimationMolangScope.canonicalNamespace(path))) {
                return Math.PI;
            }
            return null;
        }
        if (expr instanceof UnaryExpression unary) {
            Double inner = tryFoldConstant(unary.expression());
            if (inner == null) return null;
            return switch (unary.op()) {
                case ARITHMETICAL_NEGATION -> -inner;
                case LOGICAL_NEGATION -> inner == 0.0 ? 1.0 : 0.0;
                case RETURN -> inner;
            };
        }
        if (expr instanceof BinaryExpression bin) {
            BinaryExpression.Op op = bin.op();
            if (op == BinaryExpression.Op.ASSIGN || op == BinaryExpression.Op.ARROW
                    || op == BinaryExpression.Op.NULL_COALESCE || op == BinaryExpression.Op.CONDITIONAL) {
                return null;
            }
            Double a = tryFoldConstant(bin.left());
            Double b = tryFoldConstant(bin.right());
            if (a == null || b == null) return null;
            return evalBinaryOp(op, a, b);
        }
        if (expr instanceof TernaryConditionalExpression tern) {
            Double cond = tryFoldConstant(tern.condition());
            if (cond == null) return null;
            return tryFoldConstant(cond != 0.0 ? tern.trueExpression() : tern.falseExpression());
        }
        if (expr instanceof CallExpression call) {
            String path = AnimationMolangScope.extractPath(call.function());
            if (path == null) return null;
            String canonical = AnimationMolangScope.canonicalNamespace(path);
            if (!canonical.startsWith("math.")) return null;
            String fn = canonical.substring(5);
            if ("random".equals(fn) || "random_integer".equals(fn)) {
                return null;
            }
            List<Expression> args = call.arguments();
            double[] vals = new double[args.size()];
            for (int i = 0; i < args.size(); i++) {
                Double v = tryFoldConstant(args.get(i));
                if (v == null) return null;
                vals[i] = v;
            }
            return evalPureMath(fn, vals);
        }
        return null;
    }

    private static FastNode compileFastNode(Expression expr) {
        Double folded = tryFoldConstant(expr);
        if (folded != null) {
            final double c = Double.isFinite(folded) ? folded : 0.0;
            return ctx -> c;
        }
        if (expr instanceof AccessExpression access) {
            String path = AnimationMolangScope.extractPath(access);
            if (path == null) return null;
            String canonical = AnimationMolangScope.canonicalNamespace(path);
            if (canonical.startsWith("query.")) {
                return ctx -> ctx.query(canonical);
            }
            if (canonical.startsWith("variable.")) {
                return ctx -> ctx.variable(canonical);
            }
            if (canonical.startsWith("temp.")) {
                return ctx -> ctx.temporary(canonical);
            }
            return null;
        }
        if (expr instanceof UnaryExpression unary) {
            FastNode inner = compileFastNode(unary.expression());
            if (inner == null) return null;
            return switch (unary.op()) {
                case ARITHMETICAL_NEGATION -> ctx -> -inner.eval(ctx);
                case LOGICAL_NEGATION -> ctx -> inner.eval(ctx) == 0.0 ? 1.0 : 0.0;
                case RETURN -> inner;
            };
        }
        if (expr instanceof BinaryExpression bin) {
            BinaryExpression.Op op = bin.op();
            if (op == BinaryExpression.Op.ASSIGN || op == BinaryExpression.Op.ARROW
                    || op == BinaryExpression.Op.NULL_COALESCE || op == BinaryExpression.Op.CONDITIONAL) {
                return null;
            }
            FastNode left = compileFastNode(bin.left());
            FastNode right = compileFastNode(bin.right());
            if (left == null || right == null) return null;
            if (op == BinaryExpression.Op.AND) {
                return ctx -> (left.eval(ctx) != 0.0 && right.eval(ctx) != 0.0) ? 1.0 : 0.0;
            }
            if (op == BinaryExpression.Op.OR) {
                return ctx -> (left.eval(ctx) != 0.0 || right.eval(ctx) != 0.0) ? 1.0 : 0.0;
            }
            return ctx -> evalBinaryOp(op, left.eval(ctx), right.eval(ctx));
        }
        if (expr instanceof TernaryConditionalExpression tern) {
            FastNode cond = compileFastNode(tern.condition());
            FastNode tNode = compileFastNode(tern.trueExpression());
            FastNode fNode = compileFastNode(tern.falseExpression());
            if (cond == null || tNode == null || fNode == null) return null;
            return ctx -> cond.eval(ctx) != 0.0 ? tNode.eval(ctx) : fNode.eval(ctx);
        }
        if (expr instanceof CallExpression call) {
            String path = AnimationMolangScope.extractPath(call.function());
            if (path == null) return null;
            String canonical = AnimationMolangScope.canonicalNamespace(path);
            if (canonical.startsWith("query.")) {
                return ctx -> ctx.query(canonical);
            }
            if (!canonical.startsWith("math.")) return null;
            String fn = canonical.substring(5);
            List<Expression> args = call.arguments();
            FastNode[] argNodes = new FastNode[args.size()];
            for (int i = 0; i < args.size(); i++) {
                argNodes[i] = compileFastNode(args.get(i));
                if (argNodes[i] == null) return null;
            }
            if ("random".equals(fn)) {
                FastNode lo = argNodes.length > 0 ? argNodes[0] : c -> 0.0;
                FastNode hi = argNodes.length > 1 ? argNodes[1] : c -> 1.0;
                return ctx -> {
                    double a = lo.eval(ctx);
                    double b = hi.eval(ctx);
                    return a + ctx.random().nextDouble() * (b - a);
                };
            }
            if ("random_integer".equals(fn)) {
                FastNode lo = argNodes.length > 0 ? argNodes[0] : c -> 0.0;
                FastNode hi = argNodes.length > 1 ? argNodes[1] : c -> 1.0;
                return ctx -> {
                    double a = lo.eval(ctx);
                    double b = hi.eval(ctx);
                    int min = (int) Math.ceil(Math.min(a, b));
                    int max = (int) Math.floor(Math.max(a, b));
                    return max < min ? min : min + ctx.random().nextInt(max - min + 1);
                };
            }
            if (argNodes.length == 1) {
                FastNode a0 = argNodes[0];
                return switch (fn) {
                    case "sin" -> ctx -> Math.sin(Math.toRadians(a0.eval(ctx)));
                    case "cos" -> ctx -> Math.cos(Math.toRadians(a0.eval(ctx)));
                    case "tan" -> ctx -> Math.tan(Math.toRadians(a0.eval(ctx)));
                    case "abs" -> ctx -> Math.abs(a0.eval(ctx));
                    case "floor" -> ctx -> Math.floor(a0.eval(ctx));
                    case "ceil" -> ctx -> Math.ceil(a0.eval(ctx));
                    case "sqrt" -> ctx -> { double v = a0.eval(ctx); return v <= 0.0 ? 0.0 : Math.sqrt(v); };
                    default -> ctx -> evalPureMath(fn, new double[] { a0.eval(ctx) });
                };
            }
            return ctx -> {
                double[] vals = new double[argNodes.length];
                for (int i = 0; i < argNodes.length; i++) {
                    vals[i] = argNodes[i].eval(ctx);
                }
                return evalPureMath(fn, vals);
            };
        }
        return null;
    }

    private static double evalBinaryOp(BinaryExpression.Op op, double a, double b) {
        return switch (op) {
            case ADD -> a + b;
            case SUB -> a - b;
            case MUL -> a * b;
            case DIV -> b == 0.0 ? 0.0 : a / b;
            case MOD -> b == 0.0 ? a : a % b;
            case POW -> Math.pow(a, b);
            case EQ -> Math.abs(a - b) <= 1.0E-6 ? 1.0 : 0.0;
            case NEQ -> Math.abs(a - b) > 1.0E-6 ? 1.0 : 0.0;
            case LT -> a < b ? 1.0 : 0.0;
            case LTE -> a <= b ? 1.0 : 0.0;
            case GT -> a > b ? 1.0 : 0.0;
            case GTE -> a >= b ? 1.0 : 0.0;
            case AND -> (a != 0.0 && b != 0.0) ? 1.0 : 0.0;
            case OR -> (a != 0.0 || b != 0.0) ? 1.0 : 0.0;
            default -> 0.0;
        };
    }

    private static double evalPureMath(String fn, double[] v) {
        double a0 = v.length > 0 ? v[0] : 0.0;
        double a1 = v.length > 1 ? v[1] : 0.0;
        double a2 = v.length > 2 ? v[2] : 0.0;
        return switch (fn) {
            case "abs" -> Math.abs(a0);
            case "sin" -> Math.sin(Math.toRadians(a0));
            case "cos" -> Math.cos(Math.toRadians(a0));
            case "tan" -> Math.tan(Math.toRadians(a0));
            case "asin" -> Math.toDegrees(Math.asin(Math.max(-1.0, Math.min(1.0, a0))));
            case "acos" -> Math.toDegrees(Math.acos(Math.max(-1.0, Math.min(1.0, a0))));
            case "atan" -> Math.toDegrees(Math.atan(a0));
            case "atan2" -> Math.toDegrees(Math.atan2(a0, a1));
            case "floor" -> Math.floor(a0);
            case "ceil" -> Math.ceil(a0);
            case "round" -> Math.rint(a0);
            case "trunc" -> a0 < 0.0 ? Math.ceil(a0) : Math.floor(a0);
            case "sqrt" -> a0 <= 0.0 ? 0.0 : Math.sqrt(a0);
            case "pow" -> Math.pow(a0, a1);
            case "exp" -> Math.exp(a0);
            case "ln" -> a0 <= 0.0 ? 0.0 : Math.log(a0);
            case "mod" -> a1 == 0.0 ? 0.0 : a0 % a1;
            case "min" -> Math.min(a0, a1);
            case "max" -> Math.max(a0, a1);
            case "clamp" -> Math.max(a1, Math.min(a2, a0));
            case "lerp" -> a0 + (a1 - a0) * a2;
            case "lerprotate" -> {
                double diff = ((a1 - a0 + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
                yield a0 + diff * a2;
            }
            case "hermite_blend" -> {
                double t = Math.max(0.0, Math.min(1.0, a0));
                yield 3.0 * t * t - 2.0 * t * t * t;
            }
            case "sign" -> Math.signum(a0);
            case "copy_sign" -> Math.copySign(a0, a1);
            case "min_angle" -> {
                double angle = a0 % 360.0;
                if (angle >= 180.0) angle -= 360.0;
                if (angle < -180.0) angle += 360.0;
                yield angle;
            }
            case "pi" -> Math.PI;
            default -> 0.0;
        };
    }

    private static String lowercaseOutsideQuotes(String input) {
        StringBuilder sb = new StringBuilder(input.length());
        boolean inQuote = false;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '\'') {
                inQuote = !inQuote;
                sb.append(c);
            } else if (!inQuote && c >= 'A' && c <= 'Z') {
                sb.append((char) (c + ('a' - 'A')));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static final class AnimationMolangScope implements ContextualScope {
        private final Map<String, ObjectProperty> globals = new HashMap<>();
        private boolean readOnly;

        @Override
        public Value index(Value array, Value index, ExecutionContext<?> context) {
            return Value.nil();
        }

        @Override
        public Value binary(BinaryExpression expression, ExecutionContext<?> context) {
            BinaryExpression.Op op = expression.op();
            if (op == BinaryExpression.Op.ASSIGN || op == BinaryExpression.Op.ARROW
                    || op == BinaryExpression.Op.NULL_COALESCE || op == BinaryExpression.Op.CONDITIONAL) {
                return null;
            }
            if (op == BinaryExpression.Op.AND) {
                return Value.of(context.eval(expression.left()).getAsNumber() != 0.0
                        && context.eval(expression.right()).getAsNumber() != 0.0);
            }
            if (op == BinaryExpression.Op.OR) {
                return Value.of(context.eval(expression.left()).getAsNumber() != 0.0
                        || context.eval(expression.right()).getAsNumber() != 0.0);
            }
            double a = context.eval(expression.left()).getAsNumber();
            double b = context.eval(expression.right()).getAsNumber();
            return switch (op) {
                case ADD -> NumberValue.of(a + b);
                case SUB -> NumberValue.of(a - b);
                case MUL -> NumberValue.of(a * b);
                case DIV -> NumberValue.of(b == 0.0 ? 0.0 : a / b);
                case MOD -> NumberValue.of(b == 0.0 ? a : a % b);
                case POW -> NumberValue.of(Math.pow(a, b));
                case EQ -> Value.of(Math.abs(a - b) <= 1.0E-6);
                case NEQ -> Value.of(Math.abs(a - b) > 1.0E-6);
                case LT -> Value.of(a < b);
                case LTE -> Value.of(a <= b);
                case GT -> Value.of(a > b);
                case GTE -> Value.of(a >= b);
                default -> NumberValue.zero();
            };
        }

        @Override
        public boolean truth(Value value) {
            return value != null && value.getAsNumber() != 0.0;
        }

        @Override
        public Value call(CallExpression expression, ExecutionContext<?> context) {
            String path = extractPath(expression.function());
            if (path == null) {
                return NumberValue.zero();
            }
            String canonical = canonicalNamespace(path);
            BedrockMolangContext owner = (BedrockMolangContext) context.entity();
            List<Expression> args = expression.arguments();
            if (canonical.startsWith("math.")) {
                return NumberValue.of(evalMath(canonical.substring(5), args, context, owner));
            }
            if (canonical.startsWith("query.")) {
                return NumberValue.of(owner.query(canonical));
            }
            return NumberValue.zero();
        }

        @Override
        public Value resolve(String name, ExecutionContext<?> context) {
            String lower = name.toLowerCase(Locale.ROOT);
            return switch (lower) {
                case "q", "query" -> new NamespacePath("query");
                case "v", "variable" -> new NamespacePath("variable");
                case "t", "temp" -> new NamespacePath("temp");
                case "c", "context" -> new NamespacePath("context");
                case "math" -> new NamespacePath("math");
                case "true" -> NumberValue.one();
                case "false" -> NumberValue.zero();
                default -> globals.containsKey(lower) ? globals.get(lower).value() : NumberValue.zero();
            };
        }

        @Override
        public Value access(Value object, String name, ExecutionContext<?> context, boolean callable) {
            if (!(object instanceof NamespacePath ns)) {
                return NumberValue.zero();
            }
            String full = ns.prefix + "." + name.toLowerCase(Locale.ROOT);
            if (callable) {
                return new NamespacePath(full);
            }
            BedrockMolangContext owner = (BedrockMolangContext) context.entity();
            if (full.equals("math.pi")) {
                return NumberValue.of(Math.PI);
            }
            if (full.startsWith("query.")) {
                return NumberValue.of(owner.query(full));
            }
            if (full.startsWith("variable.")) {
                return NumberValue.of(owner.variable(full));
            }
            if (full.startsWith("temp.")) {
                return NumberValue.of(owner.temporary(full));
            }
            return NumberValue.zero();
        }

        @Override
        public void assign(Expression target, Value value, ExecutionContext<?> context) {
            String path = extractPath(target);
            if (path == null || value == null) {
                return;
            }
            String canonical = canonicalNamespace(path);
            BedrockMolangContext owner = (BedrockMolangContext) context.entity();
            double numeric = value.getAsNumber();
            if (canonical.startsWith("variable.")) {
                owner.setVariable(canonical, numeric);
            } else if (canonical.startsWith("temp.")) {
                owner.setTemporary(canonical, numeric);
            }
        }

        @Override
        public Object reference(Value value, ExecutionContext<?> context) {
            return value;
        }

        @Override
        public boolean canIterate(Value value) {
            return false;
        }

        @Override
        public float loopLimit() {
            return 1024.0F;
        }

        @Override
        public ObjectProperty getProperty(String name) {
            return globals.get(name.toLowerCase(Locale.ROOT));
        }

        @Override
        public Map<String, ObjectProperty> entries() {
            return globals;
        }

        @Override
        public boolean readOnly() {
            return readOnly;
        }

        @Override
        public void readOnly(boolean readOnly) {
            this.readOnly = readOnly;
        }

        @Override
        public ContextualScope copy() {
            AnimationMolangScope copy = new AnimationMolangScope();
            copy.globals.putAll(this.globals);
            copy.readOnly = this.readOnly;
            return copy;
        }

        private static double evalMath(String fn, List<Expression> args, ExecutionContext<?> ctx, BedrockMolangContext owner) {
            return switch (fn) {
                case "abs" -> Math.abs(arg(args, 0, ctx));
                case "sin" -> Math.sin(Math.toRadians(arg(args, 0, ctx)));
                case "cos" -> Math.cos(Math.toRadians(arg(args, 0, ctx)));
                case "tan" -> Math.tan(Math.toRadians(arg(args, 0, ctx)));
                case "asin" -> Math.toDegrees(Math.asin(clamp(arg(args, 0, ctx), -1.0, 1.0)));
                case "acos" -> Math.toDegrees(Math.acos(clamp(arg(args, 0, ctx), -1.0, 1.0)));
                case "atan" -> Math.toDegrees(Math.atan(arg(args, 0, ctx)));
                case "atan2" -> Math.toDegrees(Math.atan2(arg(args, 0, ctx), arg(args, 1, ctx)));
                case "floor" -> Math.floor(arg(args, 0, ctx));
                case "ceil" -> Math.ceil(arg(args, 0, ctx));
                case "round" -> Math.rint(arg(args, 0, ctx));
                case "trunc" -> {
                    double v = arg(args, 0, ctx);
                    yield v < 0.0 ? Math.ceil(v) : Math.floor(v);
                }
                case "sqrt" -> {
                    double v = arg(args, 0, ctx);
                    yield v <= 0.0 ? 0.0 : Math.sqrt(v);
                }
                case "pow" -> Math.pow(arg(args, 0, ctx), arg(args, 1, ctx));
                case "exp" -> Math.exp(arg(args, 0, ctx));
                case "ln" -> {
                    double v = arg(args, 0, ctx);
                    yield v <= 0.0 ? 0.0 : Math.log(v);
                }
                case "mod" -> {
                    double a = arg(args, 0, ctx);
                    double b = arg(args, 1, ctx);
                    yield b == 0.0 ? 0.0 : a % b;
                }
                case "min" -> Math.min(arg(args, 0, ctx), arg(args, 1, ctx));
                case "max" -> Math.max(arg(args, 0, ctx), arg(args, 1, ctx));
                case "clamp" -> clamp(arg(args, 0, ctx), arg(args, 1, ctx), arg(args, 2, ctx));
                case "lerp" -> {
                    double a = arg(args, 0, ctx);
                    double b = arg(args, 1, ctx);
                    double t = arg(args, 2, ctx);
                    yield a + (b - a) * t;
                }
                case "lerprotate" -> {
                    double start = arg(args, 0, ctx);
                    double end = arg(args, 1, ctx);
                    double t = arg(args, 2, ctx);
                    double diff = ((end - start + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
                    yield start + diff * t;
                }
                case "hermite_blend" -> {
                    double t = clamp(arg(args, 0, ctx), 0.0, 1.0);
                    yield 3.0 * t * t - 2.0 * t * t * t;
                }
                case "sign" -> Math.signum(arg(args, 0, ctx));
                case "copy_sign" -> Math.copySign(arg(args, 0, ctx), arg(args, 1, ctx));
                case "min_angle" -> {
                    double angle = arg(args, 0, ctx) % 360.0;
                    if (angle >= 180.0) angle -= 360.0;
                    if (angle < -180.0) angle += 360.0;
                    yield angle;
                }
                case "pi" -> Math.PI;
                case "random" -> {
                    double lo = arg(args, 0, ctx);
                    double hi = arg(args, 1, ctx);
                    yield lo + owner.random().nextDouble() * (hi - lo);
                }
                case "random_integer" -> {
                    int lo = (int) Math.ceil(Math.min(arg(args, 0, ctx), arg(args, 1, ctx)));
                    int hi = (int) Math.floor(Math.max(arg(args, 0, ctx), arg(args, 1, ctx)));
                    yield hi < lo ? lo : lo + owner.random().nextInt(hi - lo + 1);
                }
                default -> 0.0;
            };
        }

        private static double arg(List<Expression> args, int idx, ExecutionContext<?> ctx) {
            if (idx >= args.size()) {
                return 0.0;
            }
            Value val = ctx.eval(args.get(idx));
            if (val == null) {
                return 0.0;
            }
            double number = val.getAsNumber();
            return Double.isFinite(number) ? number : 0.0;
        }

        private static double clamp(double value, double min, double max) {
            return Math.max(min, Math.min(max, value));
        }

        private static String extractPath(Expression expr) {
            if (expr instanceof IdentifierExpression id) {
                return id.name();
            }
            if (expr instanceof AccessExpression access) {
                String parent = extractPath(access.object());
                return parent == null ? null : parent + "." + access.property();
            }
            return null;
        }

        private static String canonicalNamespace(String path) {
            String lower = path.toLowerCase(Locale.ROOT);
            if (lower.startsWith("q.")) return "query." + lower.substring(2);
            if (lower.startsWith("v.")) return "variable." + lower.substring(2);
            if (lower.startsWith("t.")) return "temp." + lower.substring(2);
            if (lower.startsWith("c.")) return "context." + lower.substring(2);
            return lower;
        }
    }

    private record NamespacePath(String prefix) implements ObjectValue {
        @Override
        public ObjectProperty getProperty(String name) {
            return null;
        }

        @Override
        public Map<String, ObjectProperty> entries() {
            return Map.of();
        }
    }
}
