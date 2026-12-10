package dev.runrender.engine.expr;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Infix mathematical expression parser and zero-allocation RPN bytecode evaluator for RunRender skill formulas.
 */
public final class ExprEngine {
    private static final Pattern ASSET_ID = Pattern.compile("^[a-z0-9_.-]+:[a-z0-9_./-]+$");
    private static final Pattern BARE_ID = Pattern.compile("^[a-z0-9_./-]+$");

    private static final byte OP_CONST = 1;
    private static final byte OP_VAR = 2;
    private static final byte OP_STACK = 3;
    private static final byte OP_NEG = 4;
    private static final byte OP_ADD = 5;
    private static final byte OP_SUB = 6;
    private static final byte OP_MUL = 7;
    private static final byte OP_DIV = 8;
    private static final byte OP_POW = 9;
    private static final byte OP_ABS = 10;
    private static final byte OP_MIN = 11;
    private static final byte OP_MAX = 12;
    private static final byte OP_CLAMP = 13;
    private static final byte OP_LERP = 14;
    private static final byte OP_SQRT = 15;
    private static final byte OP_SIN = 16;
    private static final byte OP_COS = 17;
    private static final byte OP_FLOOR = 18;
    private static final byte OP_CEIL = 19;
    private static final byte OP_ROUND = 20;

    private ExprEngine() {}

    public static Compiled compile(String expression) {
        if (expression == null || expression.isBlank()) {
            throw new IllegalArgumentException("Expression must not be blank");
        }
        return compile(expression, false);
    }

    static Compiled compileSpawnCount(String expression) {
        if (expression == null || expression.isBlank() || expression.length() > 128) {
            throw new IllegalArgumentException("Spawn count expression must be 1..128 characters");
        }
        return compile(expression, true);
    }

    private static Compiled compile(String expression, boolean spawnCount) {
        Parser parser = new Parser(expression, spawnCount);
        parser.parseExpression();
        if (parser.pos < parser.len) {
            throw new IllegalArgumentException("Unexpected token at position " + parser.pos + " in '" + expression + "'");
        }
        return parser.build();
    }

    /**
     * Compiled RPN expression backed by flat primitive arrays for zero-allocation evaluation.
     */
    public static final class Compiled {
        private final String source;
        private final byte[] ops;
        private final double[] constValues;
        private final int[] indices;
        private final String[] stackIds;
        private final String[] stackAltIds;
        private final boolean[] stackIsCaster;
        private final boolean usesTarget;
        private final boolean usesNearbyTargets;
        private final boolean usesDamageMult;
        private final boolean usesRadiusMult;
        private final boolean usesOverkillAmount;

        private Compiled(
                String source,
                byte[] ops,
                double[] constValues,
                int[] indices,
                String[] stackIds,
                String[] stackAltIds,
                boolean[] stackIsCaster,
                boolean usesTarget,
                boolean usesDamageMult,
                boolean usesRadiusMult,
                boolean usesOverkillAmount
        ) {
            this.source = source;
            this.ops = ops;
            this.constValues = constValues;
            this.indices = indices;
            this.stackIds = stackIds;
            this.stackAltIds = stackAltIds;
            this.stackIsCaster = stackIsCaster;
            this.usesTarget = usesTarget;
            boolean nearby = false;
            for (int i = 0; i < ops.length; i++) {
                if (ops[i] == OP_VAR && indices[i] == ExprContext.SLOT_NEARBY_TARGETS) nearby = true;
            }
            this.usesNearbyTargets = nearby;
            this.usesDamageMult = usesDamageMult;
            this.usesRadiusMult = usesRadiusMult;
            this.usesOverkillAmount = usesOverkillAmount;
        }

        public String source() {
            return source;
        }

        public boolean usesNearbyTargets() {
            return usesNearbyTargets;
        }

        public boolean usesTarget() {
            return usesTarget;
        }

        public boolean usesDamageMult() {
            return usesDamageMult;
        }

        public boolean usesRadiusMult() {
            return usesRadiusMult;
        }

        public boolean usesOverkillAmount() {
            return usesOverkillAmount;
        }

        public int stackQueryCount() {
            return stackIds.length;
        }

        public boolean stackIsCaster(int idx) {
            return stackIsCaster[idx];
        }

        public String stackPrimaryId(int idx) {
            return stackIds[idx];
        }

        public String stackAltId(int idx) {
            return stackAltIds[idx];
        }

        public double eval(ExprContext ctx) {
            if (ctx == null) return 0.0;
            ctx.clearFaults();
            double[] stack = ctx.evalStack;
            int sp = 0;
            int fault = ExprContext.FAULT_NONE;

            for (int ip = 0; ip < ops.length; ip++) {
                byte op = ops[ip];
                switch (op) {
                    case OP_CONST -> {
                        if (sp >= stack.length) return failNonFinite(ctx);
                        stack[sp++] = constValues[indices[ip]];
                    }
                    case OP_VAR -> {
                        if (sp >= stack.length) return failNonFinite(ctx);
                        stack[sp++] = ctx.vars[indices[ip]];
                    }
                    case OP_STACK -> {
                        if (sp >= stack.length) return failNonFinite(ctx);
                        stack[sp++] = ctx.stackValues[indices[ip]];
                    }
                    case OP_NEG -> stack[sp - 1] = -stack[sp - 1];
                    case OP_ABS -> stack[sp - 1] = Math.abs(stack[sp - 1]);
                    case OP_SQRT -> {
                        double x = stack[sp - 1];
                        if (x < 0.0) {
                            fault |= ExprContext.FAULT_SQRT_NEG;
                            stack[sp - 1] = 0.0;
                        } else {
                            stack[sp - 1] = Math.sqrt(x);
                        }
                    }
                    case OP_SIN -> stack[sp - 1] = Math.sin(stack[sp - 1]);
                    case OP_COS -> stack[sp - 1] = Math.cos(stack[sp - 1]);
                    case OP_FLOOR -> stack[sp - 1] = Math.floor(stack[sp - 1]);
                    case OP_CEIL -> stack[sp - 1] = Math.ceil(stack[sp - 1]);
                    case OP_ROUND -> stack[sp - 1] = Math.rint(stack[sp - 1]);
                    case OP_ADD -> {
                        double b = stack[--sp];
                        stack[sp - 1] = stack[sp - 1] + b;
                    }
                    case OP_SUB -> {
                        double b = stack[--sp];
                        stack[sp - 1] = stack[sp - 1] - b;
                    }
                    case OP_MUL -> {
                        double b = stack[--sp];
                        stack[sp - 1] = stack[sp - 1] * b;
                    }
                    case OP_DIV -> {
                        double b = stack[--sp];
                        double a = stack[sp - 1];
                        if (!Double.isFinite(b) || Math.abs(b) < 1.0e-12) {
                            fault |= ExprContext.FAULT_DIV_ZERO;
                            stack[sp - 1] = 0.0;
                        } else {
                            stack[sp - 1] = a / b;
                        }
                    }
                    case OP_POW -> {
                        double b = stack[--sp];
                        double a = stack[sp - 1];
                        double r = Math.pow(a, b);
                        if (!Double.isFinite(r)) {
                            fault |= ExprContext.FAULT_NON_FINITE;
                            r = 0.0;
                        }
                        stack[sp - 1] = r;
                    }
                    case OP_MIN -> {
                        double b = stack[--sp];
                        stack[sp - 1] = Math.min(stack[sp - 1], b);
                    }
                    case OP_MAX -> {
                        double b = stack[--sp];
                        stack[sp - 1] = Math.max(stack[sp - 1], b);
                    }
                    case OP_CLAMP -> {
                        double hi = stack[--sp];
                        double lo = stack[--sp];
                        double v = stack[sp - 1];
                        if (!Double.isFinite(v) || !Double.isFinite(lo) || !Double.isFinite(hi)) {
                            fault |= ExprContext.FAULT_NON_FINITE;
                            stack[sp - 1] = 0.0;
                        } else if (lo > hi) {
                            fault |= ExprContext.FAULT_CLAMP_RANGE;
                            stack[sp - 1] = 0.0;
                        } else {
                            stack[sp - 1] = Math.clamp(v, lo, hi);
                        }
                    }
                    case OP_LERP -> {
                        double t = stack[--sp];
                        double b = stack[--sp];
                        double a = stack[sp - 1];
                        stack[sp - 1] = a + (b - a) * t;
                    }
                    default -> {
                        return failNonFinite(ctx);
                    }
                }
                if (!Double.isFinite(stack[sp - 1])) {
                    fault |= ExprContext.FAULT_NON_FINITE;
                    stack[sp - 1] = 0.0;
                }
            }
            ctx.lastFaultMask = fault;
            double out = sp > 0 ? stack[0] : 0.0;
            if (!Double.isFinite(out)) {
                ctx.lastFaultMask |= ExprContext.FAULT_NON_FINITE;
                return 0.0;
            }
            return out;
        }

        private static double failNonFinite(ExprContext ctx) {
            ctx.lastFaultMask |= ExprContext.FAULT_NON_FINITE;
            return 0.0;
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof Compiled other && source.equals(other.source);
        }

        @Override
        public int hashCode() {
            return source.hashCode();
        }
    }

    private static final class Parser {
        final String src;
        final int len;
        int pos = 0;

        int opCount = 0;
        byte[] ops = new byte[16];
        int[] indices = new int[16];
        final List<Double> consts = new ArrayList<>();
        final List<String> stackIds = new ArrayList<>();
        final List<String> stackAltIds = new ArrayList<>();
        final List<Boolean> stackIsCaster = new ArrayList<>();
        boolean usesTarget = false;
        boolean usesDamageMult = false;
        boolean usesRadiusMult = false;
        boolean usesOverkillAmount = false;
        int maxStackDepth = 0;
        int curStackDepth = 0;

        final boolean spawnCount;

        Parser(String src, boolean spawnCount) {
            this.spawnCount = spawnCount;
            this.src = src.trim();
            this.len = this.src.length();
        }

        private void skipWs() {
            while (pos < len && Character.isWhitespace(src.charAt(pos))) {
                pos++;
            }
        }

        private boolean peek(char c) {
            skipWs();
            return pos < len && src.charAt(pos) == c;
        }

        private boolean match(char c) {
            if (peek(c)) {
                pos++;
                return true;
            }
            return false;
        }

        void parseExpression() {
            parseAddSub();
        }

        private void parseAddSub() {
            parseMulDiv();
            while (true) {
                if (match('+')) {
                    parseMulDiv();
                    emit(OP_ADD, 0, -1);
                } else if (match('-')) {
                    parseMulDiv();
                    emit(OP_SUB, 0, -1);
                } else {
                    return;
                }
            }
        }

        private void parseMulDiv() {
            parseUnary();
            while (true) {
                if (match('*')) {
                    parseUnary();
                    emit(OP_MUL, 0, -1);
                } else if (match('/')) {
                    parseUnary();
                    emit(OP_DIV, 0, -1);
                } else {
                    return;
                }
            }
        }

        private void parseUnary() {
            if (match('+')) {
                parseUnary();
                return;
            }
            if (match('-')) {
                parseUnary();
                emit(OP_NEG, 0, 0);
                return;
            }
            parsePower();
        }

        private void parsePower() {
            parsePrimary();
            if (match('^')) {
                parseUnary();
                emit(OP_POW, 0, -1);
            }
        }

        private void parsePrimary() {
            skipWs();
            if (pos >= len) {
                throw new IllegalArgumentException("Unexpected end of expression '" + src + "'");
            }
            char c = src.charAt(pos);
            if (c == '(') {
                pos++;
                parseExpression();
                if (!match(')')) {
                    throw new IllegalArgumentException("Missing ')' at position " + pos + " in '" + src + "'");
                }
                return;
            }
            if ((c >= '0' && c <= '9') || c == '.') {
                parseNumber();
                return;
            }
            if (isIdentStart(c)) {
                parseIdentifierOrCall();
                return;
            }
            throw new IllegalArgumentException("Unexpected character '" + c + "' at position " + pos + " in '" + src + "'");
        }

        private void parseNumber() {
            int start = pos;
            boolean seenDot = false;
            boolean seenExp = false;
            while (pos < len) {
                char ch = src.charAt(pos);
                if (ch >= '0' && ch <= '9') {
                    pos++;
                } else if (ch == '.' && !seenDot && !seenExp) {
                    seenDot = true;
                    pos++;
                } else if ((ch == 'e' || ch == 'E') && !seenExp) {
                    seenExp = true;
                    pos++;
                    if (pos < len && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) {
                        pos++;
                    }
                } else {
                    break;
                }
            }
            String token = src.substring(start, pos);
            double val;
            try {
                val = Double.parseDouble(token);
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("Invalid number '" + token + "' in '" + src + "'");
            }
            if (!Double.isFinite(val)) {
                throw new IllegalArgumentException("Non-finite number '" + token + "' in '" + src + "'");
            }
            int idx = consts.size();
            consts.add(val);
            emit(OP_CONST, idx, +1);
        }

        private void parseIdentifierOrCall() {
            int start = pos;
            while (pos < len && isIdentPart(src.charAt(pos))) {
                pos++;
            }
            String ident = src.substring(start, pos).toLowerCase(Locale.ROOT);
            if (match('(')) {
                parseFunctionCall(ident);
                return;
            }
            int slot = switch (ident) {
                case "nearby_targets" -> {
                    if (!spawnCount) throw new IllegalArgumentException("'nearby_targets' requires spawn_pattern.count");
                    yield ExprContext.SLOT_NEARBY_TARGETS;
                }
                case "charge_ratio" -> ExprContext.SLOT_CHARGE_RATIO;
                case "damage_mult" -> {
                    usesDamageMult = true;
                    yield ExprContext.SLOT_DAMAGE_MULT;
                }
                case "speed_mult" -> ExprContext.SLOT_SPEED_MULT;
                case "radius_mult" -> {
                    usesRadiusMult = true;
                    yield ExprContext.SLOT_RADIUS_MULT;
                }
                case "combo_step" -> ExprContext.SLOT_COMBO_STEP;
                case "caster.hp" -> ExprContext.SLOT_CASTER_HP;
                case "caster.max_hp" -> ExprContext.SLOT_CASTER_MAX_HP;
                case "caster.missing_hp" -> ExprContext.SLOT_CASTER_MISSING_HP;
                case "caster.energy" -> ExprContext.SLOT_CASTER_ENERGY;
                case "target.hp" -> {
                    usesTarget = true;
                    yield ExprContext.SLOT_TARGET_HP;
                }
                case "target.max_hp" -> {
                    usesTarget = true;
                    yield ExprContext.SLOT_TARGET_MAX_HP;
                }
                case "target.missing_hp" -> {
                    usesTarget = true;
                    yield ExprContext.SLOT_TARGET_MISSING_HP;
                }
                case "target.distance" -> {
                    usesTarget = true;
                    yield ExprContext.SLOT_TARGET_DISTANCE;
                }
                case "overkill_amount" -> {
                    usesOverkillAmount = true;
                    yield ExprContext.SLOT_OVERKILL_AMOUNT;
                }
                default -> throw new IllegalArgumentException("Unknown variable '" + ident + "' in '" + src + "'");
            };
            emit(OP_VAR, slot, +1);
        }

        private void parseFunctionCall(String name) {
            if ("target.stacks".equals(name) || "caster.stacks".equals(name)) {
                boolean isCaster = "caster.stacks".equals(name);
                if (!isCaster) usesTarget = true;
                String rawId = parseStringLiteral();
                if (!match(')')) {
                    throw new IllegalArgumentException("Expected ')' after " + name + "('...') in '" + src + "'");
                }
                int slot = registerStackQuery(isCaster, rawId);
                emit(OP_STACK, slot, +1);
                return;
            }
            int expectedArgs;
            byte op = switch (name) {
                case "abs" -> { expectedArgs = 1; yield OP_ABS; }
                case "sqrt" -> { expectedArgs = 1; yield OP_SQRT; }
                case "sin" -> { expectedArgs = 1; yield OP_SIN; }
                case "cos" -> { expectedArgs = 1; yield OP_COS; }
                case "floor" -> { expectedArgs = 1; yield OP_FLOOR; }
                case "ceil" -> { expectedArgs = 1; yield OP_CEIL; }
                case "round" -> { expectedArgs = 1; yield OP_ROUND; }
                case "min" -> { expectedArgs = 2; yield OP_MIN; }
                case "max" -> { expectedArgs = 2; yield OP_MAX; }
                case "pow" -> { expectedArgs = 2; yield OP_POW; }
                case "clamp" -> { expectedArgs = 3; yield OP_CLAMP; }
                case "lerp" -> { expectedArgs = 3; yield OP_LERP; }
                default -> throw new IllegalArgumentException("Unknown function '" + name + "' in '" + src + "'");
            };
            for (int i = 0; i < expectedArgs; i++) {
                if (i > 0 && !match(',')) {
                    throw new IllegalArgumentException(
                            "Function '" + name + "' requires " + expectedArgs + " arguments in '" + src + "'");
                }
                parseExpression();
            }
            if (!match(')')) {
                throw new IllegalArgumentException("Function '" + name + "' expected ')' at position " + pos + " in '" + src + "'");
            }
            emit(op, 0, -(expectedArgs - 1));
        }

        private String parseStringLiteral() {
            skipWs();
            if (pos >= len) {
                throw new IllegalArgumentException("Expected quoted status ID string in '" + src + "'");
            }
            char quote = src.charAt(pos);
            if (quote != '\'' && quote != '"') {
                throw new IllegalArgumentException("stacks() argument must be a quoted string literal in '" + src + "'");
            }
            pos++;
            int start = pos;
            while (pos < len && src.charAt(pos) != quote) {
                pos++;
            }
            if (pos >= len) {
                throw new IllegalArgumentException("Unterminated string literal in '" + src + "'");
            }
            String literal = src.substring(start, pos).trim().toLowerCase(Locale.ROOT);
            pos++;
            if (literal.isEmpty()) {
                throw new IllegalArgumentException("Status ID in stacks() must not be blank");
            }
            if (literal.indexOf(':') >= 0) {
                if (!ASSET_ID.matcher(literal).matches()) {
                    throw new IllegalArgumentException("Invalid status ID '" + literal + "' in stacks()");
                }
            } else if (!BARE_ID.matcher(literal).matches()) {
                throw new IllegalArgumentException("Invalid status ID '" + literal + "' in stacks()");
            }
            return literal;
        }

        private int registerStackQuery(boolean isCaster, String id) {
            for (int i = 0; i < stackIds.size(); i++) {
                if (stackIsCaster.get(i) == isCaster && stackIds.get(i).equals(id)) {
                    return i;
                }
            }
            if (stackIds.size() >= ExprContext.MAX_STACK_QUERIES) {
                throw new IllegalArgumentException(
                        "Expression exceeds max " + ExprContext.MAX_STACK_QUERIES + " distinct stacks() queries");
            }
            String alt = id.indexOf(':') < 0
                    ? "runrender:" + id
                    : (id.startsWith("runrender:") ? id.substring("runrender:".length()) : null);
            int idx = stackIds.size();
            stackIsCaster.add(isCaster);
            stackIds.add(id);
            stackAltIds.add(alt);
            return idx;
        }

        private void emit(byte op, int index, int stackDelta) {
            if (opCount == ops.length) {
                ops = Arrays.copyOf(ops, ops.length * 2);
                indices = Arrays.copyOf(indices, indices.length * 2);
            }
            ops[opCount] = op;
            indices[opCount] = index;
            opCount++;
            curStackDepth += stackDelta;
            if (curStackDepth > maxStackDepth) {
                maxStackDepth = curStackDepth;
                if (maxStackDepth > ExprContext.MAX_EVAL_STACK) {
                    throw new IllegalArgumentException("Expression exceeds max evaluation stack depth (" + ExprContext.MAX_EVAL_STACK + ")");
                }
            }
        }

        Compiled build() {
            double[] cArr = new double[consts.size()];
            for (int i = 0; i < consts.size(); i++) {
                cArr[i] = consts.get(i);
            }
            boolean[] casterArr = new boolean[stackIsCaster.size()];
            for (int i = 0; i < stackIsCaster.size(); i++) {
                casterArr[i] = stackIsCaster.get(i);
            }
            return new Compiled(
                    src,
                    Arrays.copyOf(ops, opCount),
                    cArr,
                    Arrays.copyOf(indices, opCount),
                    stackIds.toArray(String[]::new),
                    stackAltIds.toArray(String[]::new),
                    casterArr,
                    usesTarget,
                    usesDamageMult,
                    usesRadiusMult,
                    usesOverkillAmount
            );
        }

        private static boolean isIdentStart(char c) {
            return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
        }

        private static boolean isIdentPart(char c) {
            return isIdentStart(c) || (c >= '0' && c <= '9') || c == '.';
        }
    }
}
