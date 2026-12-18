package com.lensstage.app.domain

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Pure-Kotlin zero-dependency sandboxed lexer, recursive-descent parser and evaluator for Code-to-Mesh. */
object CodeCadEngine {
    const val MAX_STEPS = 40_000
    const val MAX_DEPTH = 24
    const val MAX_VERTICES = 36_000
    const val MAX_TRIANGLES = 64_000

    private val solids = setOf(
        "box", "rounded_box", "wedge", "dome", "sphere", "cylinder", "frustum", "cone",
        "torus", "ring", "disc", "wheel", "tube", "arc_tube", "lathe", "extrude",
        "rod", "taper_rod", "pillar", "roof", "gable_roof", "lantern",
        "arch", "stairs", "wall", "panel", "beam", "loft", "facet", "plant", "tree"
    )

    private val commandParameters = mapOf(
        "frustum" to listOf("rb", "rt", "h", "segs"),
        "rod" to listOf("start", "end", "r", "segs", "overlap"),
        "taper_rod" to listOf("start", "end", "rb", "rt", "segs", "overlap"),
        "disc" to listOf("r", "thickness", "axis", "segs"),
        "ring" to listOf("majorR", "minorR", "axis", "segs"),
        "wheel" to listOf("r", "width", "rim", "spokes", "axis", "segs"),
        "rounded_box" to listOf("w", "h", "d", "r"),
        "dome" to listOf("r", "h", "segs", "thickness"),
        "wedge" to listOf("w", "h", "d"),
        "arc_tube" to listOf("center", "r", "startDeg", "endDeg", "tubeR", "axis", "segs"),
        "lathe" to listOf("profile", "segs", "open", "thickness"),
        "loft" to listOf("sections"),
        "facet" to listOf("a", "b", "c", "thickness"),
        "at" to listOf("point", "pivot", "rotation"),
        "path" to listOf("count", "points", "closed", "follow"),
        "hang" to listOf("point", "drop", "radius"),
        "along" to listOf("count", "start", "end"),
        "beam" to listOf("start", "end", "width", "depth", "overlap"),
        "stack" to listOf("overlap"),
        "roof" to listOf("sides", "radius", "height", "flare", "overhang"),
        "pillar" to listOf("radius", "height"),
        "arch" to listOf("width", "height", "depth", "thickness"),
        "stairs" to listOf("width", "height", "depth", "steps"),
        "wall" to listOf("width", "height", "depth", "windowCols", "door"),
        "panel" to listOf("width", "height", "depth", "openings"),
        "lantern" to listOf("radius", "height", "cordLen"),
        "gable_roof" to listOf("width", "height", "depth", "overhang"),
        "plant" to listOf("potR", "potH", "plantH", "leaves"),
        "tree" to listOf("trunkR", "trunkH", "crownR", "crownH", "branches")
    )

    private enum class TokType {
        IDENT, NUMBER, STRING,
        LPAREN, RPAREN, LBRACE, RBRACE, LBRACK, RBRACK,
        COMMA, SEMI, ASSIGN, DOT,
        DOTDOT, DOTDOTLT,
        PLUS, MINUS, STAR, SLASH, PERCENT,
        LT, LE, GT, GE, EQ, NE, AND, OR, BANG, QUESTION, COLON,
        EOF
    }

    private data class Token(val type: TokType, val text: String, val line: Int, val offset: Int = -1)

    private fun tokenize(source: String): List<Token> {
        val tokens = mutableListOf<Token>()
        var i = 0
        var line = 1
        val n = source.length
        while (i < n) {
            val ch = source[i]
            when {
                ch == '\n' -> { line++; i++ }
                ch.isWhitespace() -> i++
                ch == '/' && i + 1 < n && source[i + 1] == '/' -> {
                    i += 2
                    while (i < n && source[i] != '\n') i++
                }
                ch == '/' && i + 1 < n && source[i + 1] == '*' -> {
                    i += 2
                    while (i + 1 < n && !(source[i] == '*' && source[i + 1] == '/')) {
                        if (source[i] == '\n') line++
                        i++
                    }
                    if (i + 1 >= n) throw CodeCadException("未闭合的块注释 /* ... */", line)
                    i += 2
                }
                ch == '"' || ch == '\'' -> {
                    val quote = ch
                    val startLine = line
                    i++
                    val sb = StringBuilder()
                    while (i < n && source[i] != quote) {
                        if (source[i] == '\n') throw CodeCadException("字符串未闭合", startLine)
                        if (source[i] == '\\' && i + 1 < n) {
                            i++
                            sb.append(source[i])
                        } else {
                            sb.append(source[i])
                        }
                        i++
                    }
                    if (i >= n) throw CodeCadException("字符串未闭合", startLine)
                    i++
                    tokens.add(Token(TokType.STRING, sb.toString(), startLine))
                }
                ch == '.' -> {
                    if (i + 2 < n && source[i + 1] == '.' && source[i + 2] == '<') {
                        tokens.add(Token(TokType.DOTDOTLT, "..<", line)); i += 3
                    } else if (i + 1 < n && source[i + 1] == '.') {
                        tokens.add(Token(TokType.DOTDOT, "..", line)); i += 2
                    } else if (i + 1 < n && source[i + 1].isDigit()) {
                        val start = i++
                        while (i < n && source[i].isDigit()) i++
                        tokens.add(Token(TokType.NUMBER, source.substring(start, i), line))
                    } else {
                        tokens.add(Token(TokType.DOT, ".", line)); i++
                    }
                }
                ch.isDigit() -> {
                    val start = i
                    while (i < n && source[i].isDigit()) i++
                    if (i < n && source[i] == '.' && !(i + 1 < n && source[i + 1] == '.')) {
                        i++
                        while (i < n && source[i].isDigit()) i++
                    }
                    tokens.add(Token(TokType.NUMBER, source.substring(start, i), line))
                }
                ch.isLetter() || ch == '_' -> {
                    val start = i
                    while (i < n && (source[i].isLetterOrDigit() || source[i] == '_')) i++
                    tokens.add(Token(TokType.IDENT, source.substring(start, i), line))
                }
                ch == '(' -> { tokens.add(Token(TokType.LPAREN, "(", line)); i++ }
                ch == ')' -> { tokens.add(Token(TokType.RPAREN, ")", line, i)); i++ }
                ch == '{' -> { tokens.add(Token(TokType.LBRACE, "{", line)); i++ }
                ch == '}' -> { tokens.add(Token(TokType.RBRACE, "}", line)); i++ }
                ch == '[' -> { tokens.add(Token(TokType.LBRACK, "[", line)); i++ }
                ch == ']' -> { tokens.add(Token(TokType.RBRACK, "]", line)); i++ }
                ch == ',' -> { tokens.add(Token(TokType.COMMA, ",", line)); i++ }
                ch == ':' -> { tokens.add(Token(TokType.COLON, ":", line)); i++ }
                ch == ';' -> { tokens.add(Token(TokType.SEMI, ";", line)); i++ }
                ch == '?' -> { tokens.add(Token(TokType.QUESTION, "?", line)); i++ }
                ch == '+' -> { tokens.add(Token(TokType.PLUS, "+", line)); i++ }
                ch == '-' -> { tokens.add(Token(TokType.MINUS, "-", line)); i++ }
                ch == '*' -> { tokens.add(Token(TokType.STAR, "*", line)); i++ }
                ch == '/' -> { tokens.add(Token(TokType.SLASH, "/", line)); i++ }
                ch == '%' -> { tokens.add(Token(TokType.PERCENT, "%", line)); i++ }
                ch == '=' -> {
                    if (i + 1 < n && source[i + 1] == '=') {
                        tokens.add(Token(TokType.EQ, "==", line)); i += 2
                    } else {
                        tokens.add(Token(TokType.ASSIGN, "=", line)); i++
                    }
                }
                ch == '!' -> {
                    if (i + 1 < n && source[i + 1] == '=') {
                        tokens.add(Token(TokType.NE, "!=", line)); i += 2
                    } else {
                        tokens.add(Token(TokType.BANG, "!", line)); i++
                    }
                }
                ch == '<' -> {
                    if (i + 1 < n && source[i + 1] == '=') {
                        tokens.add(Token(TokType.LE, "<=", line)); i += 2
                    } else {
                        tokens.add(Token(TokType.LT, "<", line)); i++
                    }
                }
                ch == '>' -> {
                    if (i + 1 < n && source[i + 1] == '=') {
                        tokens.add(Token(TokType.GE, ">=", line)); i += 2
                    } else {
                        tokens.add(Token(TokType.GT, ">", line)); i++
                    }
                }
                ch == '&' && i + 1 < n && source[i + 1] == '&' -> {
                    tokens.add(Token(TokType.AND, "&&", line)); i += 2
                }
                ch == '|' && i + 1 < n && source[i + 1] == '|' -> {
                    tokens.add(Token(TokType.OR, "||", line)); i += 2
                }
                else -> throw CodeCadException("不支持的字符 '$ch'", line)
            }
        }
        tokens.add(Token(TokType.EOF, "", line))
        return tokens
    }

    private sealed interface Expr {
        val line: Int
        data class Num(val value: Double, override val line: Int) : Expr
        data class Str(val value: String, override val line: Int) : Expr
        data class Bool(val value: Boolean, override val line: Int) : Expr
        data class Var(val name: String, override val line: Int) : Expr
        data class Arr(val items: List<Expr>, override val line: Int) : Expr
        data class Index(val array: Expr, val index: Expr, override val line: Int) : Expr
        data class Prop(val target: Expr, val field: String, override val line: Int) : Expr
        data class Unary(val op: String, val inner: Expr, override val line: Int) : Expr
        data class Binary(val op: String, val left: Expr, val right: Expr, override val line: Int) : Expr
        data class Ternary(val cond: Expr, val thenExpr: Expr, val elseExpr: Expr, override val line: Int) : Expr
        data class Call(val name: String, val args: List<Expr>, override val line: Int) : Expr
    }

    private sealed interface Stmt {
        val line: Int
        data class VarDecl(val name: String, val expr: Expr, override val line: Int) : Stmt
        data class Assign(val name: String, val expr: Expr, override val line: Int) : Stmt
        data class IfStmt(val cond: Expr, val thenBranch: List<Stmt>, val elseBranch: List<Stmt>, override val line: Int) : Stmt
        data class ForItems(val name: String, val items: Expr, val body: List<Stmt>, override val line: Int) : Stmt
        data class ForRange(
            val varName: String,
            val start: Expr,
            val end: Expr,
            val inclusive: Boolean,
            val body: List<Stmt>,
            override val line: Int
        ) : Stmt
        data class Command(
            val name: String,
            val args: List<Pair<String?, Expr>>,
            val body: List<Stmt>?,
            override val line: Int,
            val closeOffset: Int = -1
        ) : Stmt
    }

    private class Parser(private val tokens: List<Token>, private val generated: Boolean) {
        private var pos = 0
        private fun peek() = tokens[pos]
        private fun peekNext() = tokens.getOrElse(pos + 1) { tokens.last() }
        private fun advance(): Token = tokens[pos++]
        private fun match(type: TokType): Boolean {
            if (peek().type == type) {
                advance()
                return true
            }
            return false
        }
        private fun expect(type: TokType, msg: String): Token {
            val t = peek()
            if (t.type != type) throw CodeCadException("$msg（遇到 '${t.text.ifEmpty { "EOF" }}'）", t.line)
            return advance()
        }

        private fun appendStatement(list: MutableList<Stmt>) {
            val stmt = parseStmt()
            list.add(stmt)
            if (stmt !is Stmt.VarDecl) return
            while (match(TokType.COMMA)) {
                val name = expect(TokType.IDENT, "逗号后需要变量名")
                expect(TokType.ASSIGN, "变量声明需要 '='")
                list.add(Stmt.VarDecl(name.text, parseExpr(), name.line))
            }
        }

        fun parseProgram(): List<Stmt> {
            val list = mutableListOf<Stmt>()
            while (peek().type != TokType.EOF) {
                if (match(TokType.SEMI)) continue
                appendStatement(list)
            }
            return list
        }

        private fun parseBlock(): List<Stmt> {
            expect(TokType.LBRACE, "需要 '{'")
            val list = mutableListOf<Stmt>()
            while (peek().type != TokType.RBRACE) {
                if (peek().type == TokType.EOF) throw CodeCadException("缺少闭合 '}'", peek().line)
                if (match(TokType.SEMI)) continue
                appendStatement(list)
            }
            advance()
            return list
        }

        private fun parseStmt(): Stmt {
            val t = peek()
            return when {
                t.type == TokType.IDENT && (t.text == "let" || t.text == "val" || t.text == "var") -> {
                    advance()
                    val name = expect(TokType.IDENT, "需要变量名").text
                    expect(TokType.ASSIGN, "变量声明需要 '='")
                    val expr = parseExpr()
                    Stmt.VarDecl(name, expr, t.line)
                }
                t.type == TokType.IDENT && t.text == "if" -> parseIf()
                t.type == TokType.IDENT && t.text == "for" -> parseFor()
                t.type == TokType.IDENT && peekNext().type == TokType.LBRACK ->
                    throw CodeCadException("数组索引只读，不能作为独立语句或赋值目标", t.line)
                t.type == TokType.IDENT && peekNext().type == TokType.ASSIGN -> {
                    val name = advance().text
                    advance()
                    val expr = parseExpr()
                    match(TokType.SEMI)
                    Stmt.Assign(name, expr, t.line)
                }
                t.type == TokType.IDENT && peekNext().type in listOf(TokType.LPAREN, TokType.LBRACE) -> {
                    val name = advance().text
                    val args = mutableListOf<Pair<String?, Expr>>()
                    if (match(TokType.LPAREN)) {
                        if (peek().type != TokType.RPAREN) {
                            do {
                                val parameter = if (peek().type == TokType.IDENT && peekNext().type == TokType.ASSIGN) {
                                    val key = advance().text
                                    advance()
                                    key
                                } else null
                                args.add(parameter to parseExpr())
                            } while (match(TokType.COMMA))
                        }
                        expect(TokType.RPAREN, "函数调用需要 ')'")
                    } else if (name !in setOf("grounded", "stack", "floating")) {
                        throw CodeCadException("'$name' 需要参数括号", t.line)
                    }
                    if (name in solids && match(TokType.LBRACE)) {
                        // Normalize a single material suffix to the existing scoped brush.
                        val brush = parseExpr()
                        match(TokType.SEMI)
                        if ((brush !is Expr.Var && !(brush is Expr.Call && brush.name == "material")) ||
                            !match(TokType.RBRACE)) {
                            throw CodeCadException("$name 后只可指定材质。变换应写在外层：translate(x,y,z) { $name(...) }", t.line)
                        }
                        val entity = Stmt.Command(name, args, null, t.line)
                        return Stmt.Command("material", listOf(null to brush), listOf(entity), t.line)
                    }
                    val closeOffset = tokens[pos - 1].offset
                    val body = if (peek().type == TokType.LBRACE) parseBlock() else null
                    match(TokType.SEMI)
                    Stmt.Command(name, args, body, t.line, closeOffset)
                }
                else -> throw CodeCadException("无法识别的语句 '${t.text}'", t.line)
            }
        }

        private fun parseIf(): Stmt.IfStmt {
            val kw = advance()
            expect(TokType.LPAREN, "if 后需要 '('")
            val cond = parseExpr()
            expect(TokType.RPAREN, "if 条件后需要 ')'")
            val thenBranch = parseBlock()
            val elseBranch = if (peek().type == TokType.IDENT && peek().text == "else") {
                advance()
                if (peek().type == TokType.IDENT && peek().text == "if") {
                    listOf(parseIf())
                } else {
                    parseBlock()
                }
            } else emptyList()
            return Stmt.IfStmt(cond, thenBranch, elseBranch, kw.line)
        }

        private fun parseFor(): Stmt {
            val kw = advance()
            expect(TokType.LPAREN, "for 后需要 '('")
            val varName = expect(TokType.IDENT, "for 循环需要索引变量名").text
            val inTok = expect(TokType.IDENT, "for 循环需要使用 'in'")
            if (inTok.text != "in") throw CodeCadException("for 循环需要使用 'in'", inTok.line)
            val start = parseExpr()
            if (match(TokType.RPAREN)) return Stmt.ForItems(varName, start, parseBlock(), kw.line)
            val inclusive = when {
                match(TokType.DOTDOT) -> true
                match(TokType.DOTDOTLT) -> false
                else -> throw CodeCadException("for 区间需要使用 '..' 或 '..<'", peek().line)
            }
            val end = parseExpr()
            expect(TokType.RPAREN, "for 头部需要 ')'")
            val body = parseBlock()
            return Stmt.ForRange(varName, start, end, inclusive, body, kw.line)
        }

        private fun parseExpr(): Expr {
            val cond = parseOr()
            if (!match(TokType.QUESTION)) return cond
            val line = tokens[pos - 1].line
            val thenExpr = parseExpr()
            expect(TokType.COLON, "三元表达式 '?' 缺少 ':'")
            return Expr.Ternary(cond, thenExpr, parseExpr(), line)
        }

        private fun parseOr(): Expr {
            var left = parseAnd()
            while (match(TokType.OR)) {
                val line = tokens[pos - 1].line
                left = Expr.Binary("||", left, parseAnd(), line)
            }
            return left
        }

        private fun parseAnd(): Expr {
            var left = parseEq()
            while (match(TokType.AND)) {
                val line = tokens[pos - 1].line
                left = Expr.Binary("&&", left, parseEq(), line)
            }
            return left
        }

        private fun parseEq(): Expr {
            var left = parseCmp()
            while (peek().type == TokType.EQ || peek().type == TokType.NE) {
                val op = advance()
                left = Expr.Binary(op.text, left, parseCmp(), op.line)
            }
            return left
        }

        private fun parseCmp(): Expr {
            var left = parseAdd()
            while (peek().type in listOf(TokType.LT, TokType.LE, TokType.GT, TokType.GE)) {
                val op = advance()
                left = Expr.Binary(op.text, left, parseAdd(), op.line)
            }
            return left
        }

        private fun parseAdd(): Expr {
            var left = parseMul()
            while (peek().type == TokType.PLUS || peek().type == TokType.MINUS) {
                val op = advance()
                left = Expr.Binary(op.text, left, parseMul(), op.line)
            }
            return left
        }

        private fun parseMul(): Expr {
            var left = parseUnary()
            while (peek().type in listOf(TokType.STAR, TokType.SLASH, TokType.PERCENT)) {
                val op = advance()
                left = Expr.Binary(op.text, left, parseUnary(), op.line)
            }
            return left
        }

        private fun parseUnary(): Expr {
            val t = peek()
            return when (t.type) {
                TokType.MINUS -> { advance(); Expr.Unary("-", parseUnary(), t.line) }
                TokType.BANG -> { advance(); Expr.Unary("!", parseUnary(), t.line) }
                TokType.PLUS -> { advance(); parseUnary() }
                else -> parsePostfix()
            }
        }

        private fun parsePostfix(): Expr {
            var expr = parsePrimary()
            while (true) {
                when {
                    match(TokType.LBRACK) -> {
                        val line = tokens[pos - 1].line
                        val index = parseExpr()
                        expect(TokType.RBRACK, "数组索引缺少 ']'")
                        expr = Expr.Index(expr, index, line)
                    }
                    match(TokType.DOT) -> {
                        val line = tokens[pos - 1].line
                        val field = expect(TokType.IDENT, "'.' 后需要属性名（如 .x/.y/.z）").text
                        expr = Expr.Prop(expr, field, line)
                    }
                    else -> return expr
                }
            }
        }

        private fun parsePrimary(): Expr {
            val t = peek()
            return when (t.type) {
                TokType.NUMBER -> {
                    advance()
                    val v = t.text.toDoubleOrNull() ?: throw CodeCadException("非法数字 '${t.text}'", t.line)
                    Expr.Num(v, t.line)
                }
                TokType.STRING -> { advance(); Expr.Str(t.text, t.line) }
                TokType.IDENT -> {
                    advance()
                    when {
                        t.text == "true" -> Expr.Bool(true, t.line)
                        t.text == "false" -> Expr.Bool(false, t.line)
                        match(TokType.LPAREN) -> {
                            val args = mutableListOf<Expr>()
                            if (peek().type != TokType.RPAREN) {
                                do {
                                    args.add(parseExpr())
                                } while (match(TokType.COMMA))
                            }
                            expect(TokType.RPAREN, "函数 '${t.text}' 缺少 ')'")
                            Expr.Call(t.text, args, t.line)
                        }
                        else -> Expr.Var(t.text, t.line)
                    }
                }
                TokType.LBRACK -> {
                    advance()
                    val items = mutableListOf<Expr>()
                    if (peek().type != TokType.RBRACK) {
                        do {
                            items.add(parseExpr())
                        } while (match(TokType.COMMA))
                    }
                    expect(TokType.RBRACK, "数组需要 ']'")
                    Expr.Arr(items, t.line)
                }
                TokType.LPAREN -> {
                    advance()
                    val inner = parseExpr()
                    expect(TokType.RPAREN, "缺少 ')'")
                    inner
                }
                else -> throw CodeCadException("意外的表达式标记 '${t.text.ifEmpty { "EOF" }}'", t.line)
            }
        }
    }

    private data class MaterialBrush(val shade: Float = 0.82f, val color: V3? = null, val emissive: Float = 0f)

    private class Scope(val parent: Scope?) {
        private val vars = mutableMapOf<String, Any>()
        fun define(name: String, value: Any) { vars[name] = value }
        fun get(name: String, line: Int): Any = vars[name] ?: parent?.get(name, line)
            ?: throw CodeCadException("未定义变量 '$name'", line)
        fun set(name: String, value: Any, line: Int) {
            if (vars.containsKey(name)) vars[name] = value
            else if (parent != null) parent.set(name, value, line)
            else throw CodeCadException("未定义变量 '$name'", line)
        }
    }

    // The project store persists source, so carry the cylinder dialect through edits and reloads.
    private const val CYLINDER_HEADER = "// LensStage: cylinder(r,h,segs)"
    private class Evaluator(budget: MeshBudget, generated: Boolean, private val cylinderSegments: Boolean) {
        private var usedCylinderSegments = false
        private val collector = MeshCollector(budget.vertices, budget.triangles, strictIntegrity = generated)
        private val matStack = mutableListOf(Mat4.identity())
        private val brushStack = mutableListOf(MaterialBrush())
        private var steps = 0
        private var floatingDepth = 0

        private fun step(line: Int) {
            if (++steps > MAX_STEPS) {
                throw CodeCadException("脚本执行步数超出安全上限 ($MAX_STEPS)", line)
            }
        }

        fun run(stmts: List<Stmt>, startNanos: Long): CompileReport {
            val rootScope = Scope(null).apply { define("PI", PI) }
            execBlock(stmts, rootScope, 0)
            return collector.build(startNanos).copy(usedCylinderSegments = usedCylinderSegments)
        }

        private fun currentMat() = matStack.last()
        private fun currentBrush() = brushStack.last()

        private fun execBlock(stmts: List<Stmt>, scope: Scope, depth: Int) {
            if (depth > MAX_DEPTH) throw CodeCadException("嵌套深度超出上限 ($MAX_DEPTH)", stmts.firstOrNull()?.line ?: 0)
            for (s in stmts) execStmt(s, scope, depth)
        }

        private fun execStmt(s: Stmt, scope: Scope, depth: Int) {
            step(s.line)
            when (s) {
                is Stmt.VarDecl -> scope.define(s.name, evalExpr(s.expr, scope))
                is Stmt.Assign -> scope.set(s.name, evalExpr(s.expr, scope), s.line)
                is Stmt.IfStmt -> {
                    val cond = asBool(evalExpr(s.cond, scope), s.line)
                    val branch = if (cond) s.thenBranch else s.elseBranch
                    if (branch.isNotEmpty()) execBlock(branch, Scope(scope), depth + 1)
                }
                is Stmt.ForItems -> {
                    val values = evalExpr(s.items, scope) as? List<*>
                        ?: throw CodeCadException("for 需要数组或区间，例如 for (i in 0..<n)", s.line)
                    for (item in values) {
                        step(s.line)
                        val child = Scope(scope)
                        child.define(s.name, checkNotNull(item))
                        execBlock(s.body, child, depth + 1)
                    }
                }
                is Stmt.ForRange -> {
                    val start = asDouble(evalExpr(s.start, scope), s.line).roundToInt()
                    val end = asDouble(evalExpr(s.end, scope), s.line).roundToInt()
                    val last = if (s.inclusive) end else end - 1
                    val child = Scope(scope)
                    for (idx in start..last) {
                        step(s.line)
                        child.define(s.varName, idx.toDouble())
                        execBlock(s.body, Scope(child), depth + 1)
                    }
                }
                is Stmt.Command -> execCommand(s, scope, depth)
            }
        }

        private fun execCommand(cmd: Stmt.Command, scope: Scope, depth: Int) {
            val line = cmd.line
            val parameters = commandParameters[cmd.name].orEmpty()
            val values = mutableMapOf<String, Any>()
            val args = cmd.args.mapIndexed { index, (name, expr) ->
                val value = evalExpr(expr, scope)
                if (name != null || parameters.isNotEmpty()) {
                    val trailingSegs = cmd.name in setOf("cylinder", "cone", "sphere", "torus") &&
                        name == "segs" && index == cmd.args.lastIndex && index >= 1
                    if (!trailingSegs) {
                        val key = name ?: parameters.getOrNull(index)
                        if (key == null || key !in parameters || values.put(key, value) != null) {
                            throw CodeCadException("'${cmd.name}' 参数无效或重复：${key ?: index + 1}", line)
                        }
                    }
                }
                value
            }
            fun param(name: String): Any = values[name] ?: throw CodeCadException("'${cmd.name}' 缺少参数 $name", line)
            fun dim(name: String) = posDim(param(name), line)
            fun optional(name: String, default: Any) = values[name] ?: default
            fun amount(name: String, range: IntRange) = asDouble(param(name), line).roundToInt().also {
                if (it !in range) throw CodeCadException("$name 必须在 $range 范围内", line)
            }
            fun optAmount(name: String, default: Int, range: IntRange) =
                asDouble(optional(name, default.toDouble()), line).roundToInt().also {
                    if (it !in range) throw CodeCadException("$name 必须在 $range 范围内", line)
                }
            fun axisParam(default: String = "z"): String {
                val ax = (optional("axis", default) as? String
                    ?: throw CodeCadException("axis 应为 \"x\"/\"y\"/\"z\"", line)).lowercase()
                if (ax !in setOf("x", "y", "z")) throw CodeCadException("axis 只支持 \"x\"、\"y\" 或 \"z\"", line)
                return ax
            }
            fun bodyOrThrow(): List<Stmt> = cmd.body ?: throw CodeCadException("'${cmd.name}' 需要 '{ ... }' 代码块", line)
            fun pushTransform(m: Mat4, body: List<Stmt>, index: Int? = null, world: Boolean = false) {
                matStack.add(if (world) m else currentMat() * m)
                brushStack.add(currentBrush())
                try {
                    val child = Scope(scope)
                    if (index != null) child.define("idx", index.toDouble())
                    execBlock(body, child, depth + 1)
                } finally {
                    matStack.removeAt(matStack.lastIndex)
                    brushStack.removeAt(brushStack.lastIndex)
                }
            }

            when (cmd.name) {
                "part", "join" -> {
                    val count = if (cmd.name == "part") 1 else 2
                    requireArgs(cmd.name, args, count, count, line)
                    fun label(i: Int) = (args[i] as? String)?.trim()?.takeIf { it.length in 1..48 }
                        ?: throw CodeCadException("部件名须为 1..48 字符的字符串", line)
                    if (cmd.name == "join") {
                        if (cmd.body != null) throw CodeCadException("join 不接受代码块", line)
                        collector.requireJoint(label(0), label(1), line)
                    } else {
                        val start = collector.partCount
                        pushTransform(Mat4.identity(), bodyOrThrow())
                        collector.nameParts(label(0), start, line)
                    }
                }
                "grounded", "floating", "stack" -> {
                    if (cmd.name != "stack") requireArgs(cmd.name, args, 0, 0, line)
                    val body = bodyOrThrow()
                    when (cmd.name) {
                        "stack" -> {
                            val overlap = nonNegDim(optional("overlap", 0.02), line)
                            val child = Scope(scope)
                            brushStack.add(currentBrush())
                            try {
                                var top: Float? = null
                                for (statement in body) {
                                    val start = collector.partCount
                                    execBlock(listOf(statement), child, depth + 1)
                                    val bounds = collector.boundsFrom(start) ?: continue
                                    val delta = (top?.minus(overlap) ?: currentMat().transformY(0f, 0f, 0f)) - bounds.min.y
                                    collector.moveY(start, delta)
                                    top = bounds.max.y + delta
                                }
                            } finally {
                                brushStack.removeAt(brushStack.lastIndex)
                            }
                        }
                        "grounded" -> {
                            val start = collector.partCount
                            pushTransform(Mat4.identity(), body)
                            collector.boundsFrom(start)?.let { collector.moveY(start, currentMat().transformY(0f, 0f, 0f) - it.min.y) }
                        }
                        else -> {
                            floatingDepth++
                            try {
                                pushTransform(Mat4.identity(), body)
                            } finally {
                                floatingDepth--
                            }
                        }
                    }
                }
                "rod", "taper_rod" -> {
                    val start = parseVec3(param("start"), line)
                    val end = parseVec3(param("end"), line)
                    val dx = end.x - start.x; val dy = end.y - start.y; val dz = end.z - start.z
                    val length = sqrt(dx * dx + dy * dy + dz * dz)
                    if (length < 1e-5f) throw degenerateSpan(cmd.name, start, end, line)
                    val rb = if (cmd.name == "rod") posDim(param("r"), line) else nonNegDim(param("rb"), line)
                    val rt = if (cmd.name == "rod") rb else nonNegDim(param("rt"), line)
                    if (rb < 1e-4f && rt < 1e-4f) throw CodeCadException("${cmd.name} 半径不能同时为 0", line)
                    val segs = optAmount("segs", 16, 6..48)
                    val overlap = nonNegDim(optional("overlap", 0.0), line)
                    if (length + 2 * overlap > 24f) throw CodeCadException("${cmd.name} 总长须 <= 24", line)
                    emitShape(MeshPrimitives.taperRod(start, end, rb, rt, segs, overlap), line)
                }
                "disc" -> emitShape(
                    MeshPrimitives.disc(dim("r"), dim("thickness"), axisParam("z"), optAmount("segs", 24, 6..64)),
                    line
                )
                "ring" -> emitShape(
                    MeshPrimitives.ring(dim("majorR"), dim("minorR"), axisParam("z"), optAmount("segs", 28, 8..64)),
                    line
                )
                "wheel" -> {
                    val r = dim("r")
                    val width = dim("width")
                    val rim = asDouble(optional("rim", 0.22), line).toFloat().coerceIn(0.08f, 0.45f)
                    val spokes = optAmount("spokes", 8, 0..32)
                    val axis = axisParam("x")
                    val segs = optAmount("segs", 28, 8..64)
                    val tireMinor = minOf(width * 0.46f, r * rim * 0.50f).coerceAtLeast(0.008f)
                    val tireMajor = (r - tireMinor).coerceAtLeast(0.01f)
                    val rimMajor = (tireMajor - tireMinor * 0.85f).coerceAtLeast(r * 0.25f)
                    val rimMinor = maxOf(0.006f, tireMinor * 0.26f)
                    val hubR = maxOf(0.02f, r * 0.14f)
                    val axisMat = MeshPrimitives.axisTransform(axis)
                    val brush = currentBrush()
                    emitShape(MeshPrimitives.torus(tireMajor, tireMinor, segs), line, brush, currentMat() * axisMat)
                    val metalColor = brush.color?.let { c ->
                        V3(
                            (c.x * 0.3f + 0.56f).coerceIn(0f, 1f),
                            (c.y * 0.3f + 0.56f).coerceIn(0f, 1f),
                            (c.z * 0.3f + 0.58f).coerceIn(0f, 1f)
                        )
                    } ?: V3(0.76f, 0.78f, 0.81f)
                    val metalBrush = MaterialBrush(0.78f, metalColor, 0f)
                    emitShape(MeshPrimitives.torus(rimMajor, rimMinor, segs), line, metalBrush, currentMat() * axisMat)
                    emitShape(MeshPrimitives.cylinder(hubR, hubR, width, 16), line, metalBrush, currentMat() * axisMat)
                    if (spokes > 0) {
                        val spokeR = maxOf(0.005f, minOf(width * 0.16f, r * 0.028f))
                        for (s in 0 until spokes) {
                            val a = (2.0 * PI * s / spokes).toFloat()
                            val endPt = V3(rimMajor * cos(a), 0f, -rimMajor * sin(a))
                            val spokeGeo = MeshPrimitives.taperRod(V3(0f, 0f, 0f), endPt, spokeR, spokeR, 8, 0.004f)
                            emitShape(spokeGeo, line, metalBrush, currentMat() * axisMat)
                        }
                    }
                }
                "rounded_box" -> emitShape(
                    MeshPrimitives.roundedBox(dim("w"), dim("h"), dim("d"), posDim(optional("r", 0.02), line)),
                    line
                )
                "dome" -> emitShape(
                    MeshPrimitives.dome(
                        dim("r"), dim("h"), optAmount("segs", 24, 8..64),
                        nonNegDim(optional("thickness", 0.0), line)
                    ),
                    line
                )
                "wedge" -> emitShape(MeshPrimitives.wedge(dim("w"), dim("h"), dim("d")), line)
                "arc_tube" -> emitShape(
                    MeshPrimitives.arcTube(
                        parseVec3(param("center"), line),
                        dim("r"),
                        asAngleFloat(param("startDeg"), line),
                        asAngleFloat(param("endDeg"), line),
                        dim("tubeR"),
                        axisParam("z"),
                        optAmount("segs", 16, 6..32)
                    ),
                    line
                )
                "roof" -> emitShape(MeshPrimitives.roof(
                    amount("sides", 3..16), dim("radius"), dim("height"),
                    asUnitFloat(optional("flare", 0.25), line, "flare"),
                    nonNegDim(optional("overhang", 0.2), line)
                ), line)
                "pillar" -> emitShape(MeshPrimitives.pillar(dim("radius"), dim("height")), line)
                "arch" -> {
                    val width = dim("width")
                    val height = dim("height")
                    val thickness = dim("thickness")
                    if (height < width / 2 || thickness >= width / 2) {
                        throw CodeCadException("arch 需要 height >= width / 2 且 thickness < width / 2", line)
                    }
                    emitShape(MeshPrimitives.arch(width, height, dim("depth"), thickness), line)
                }
                "stairs" -> emitShape(MeshPrimitives.stairs(
                    dim("width"), dim("height"), dim("depth"), amount("steps", 1..32)
                ), line)
                "panel" -> {
                    val width = dim("width")
                    val height = dim("height")
                    val openings = parseOpenings(param("openings"), width, height, line)
                    for (cell in MeshPrimitives.panel(width, height, dim("depth"), openings)) {
                        step(line)
                        emitShape(cell, line)
                    }
                }
                "wall" -> {
                    val columns = asDouble(optional("windowCols", 0.0), line).roundToInt()
                    if (columns !in 0..16) throw CodeCadException("windowCols 必须在 0..16 范围内", line)
                    emitShape(MeshPrimitives.wall(
                        dim("width"), dim("height"), dim("depth"), columns, asBool(optional("door", false), line)
                    ), line)
                }
                "lantern" -> {
                    val (frame, body) = MeshPrimitives.lantern(
                        dim("radius"), dim("height"), nonNegDim(optional("cordLen", 0.15), line)
                    )
                    val brush = currentBrush()
                    emitShape(frame, line, MaterialBrush(color = V3(.25f, .13f, .07f)))
                    emitShape(body, line, brush.copy(color = brush.color ?: V3(1f, .28f, .12f), emissive = max(.86f, brush.emissive)))
                }
                "gable_roof" -> emitShape(MeshPrimitives.gableRoof(
                    dim("width"), dim("height"), dim("depth"), nonNegDim(optional("overhang", 0.15), line)
                ), line)
                "plant" -> {
                    val potR = posDim(optional("potR", 0.16), line)
                    val potH = posDim(optional("potH", potR * 1.65), line)
                    val plantH = posDim(optional("plantH", potH * 2.8), line)
                    val leaves = optAmount("leaves", 10, 4..24)
                    val (pot, soil, foliage) = MeshPrimitives.plantParts(potR, potH, plantH, leaves)
                    val brush = currentBrush()
                    val leafColor = brush.color?.takeIf { it.y >= it.x && it.y >= it.z && it.y >= .20f } ?: V3(.24f, .46f, .22f)
                    val potColor = brush.color?.takeIf { it.x > it.y * 1.15f } ?: V3(.58f, .40f, .28f)
                    emitShape(pot, line, MaterialBrush(.82f, potColor, 0f))
                    emitShape(soil, line, MaterialBrush(.90f, V3(.20f, .15f, .11f), 0f))
                    emitShape(foliage, line, MaterialBrush(.84f, leafColor, 0f))
                }
                "tree" -> {
                    val trunkR = posDim(optional("trunkR", 0.14), line)
                    val trunkH = posDim(optional("trunkH", 1.5), line)
                    val crownR = posDim(optional("crownR", 1.05), line)
                    val crownH = posDim(optional("crownH", 1.45), line)
                    val branches = optAmount("branches", 5, 3..8)
                    val (bark, canopy) = MeshPrimitives.treeParts(trunkR, trunkH, crownR, crownH, branches)
                    val brush = currentBrush()
                    val canopyColor = brush.color?.takeIf { it.y >= it.x * .92f && it.y >= .20f } ?: V3(.22f, .43f, .21f)
                    emitShape(bark, line, MaterialBrush(.86f, V3(.36f, .25f, .16f), 0f))
                    emitShape(canopy, line, MaterialBrush(.84f, canopyColor, 0f))
                }
                "at" -> {
                    val anchor = parseVec3(param("point"), line)
                    val pivot = values["pivot"]?.let { parseVec3(it, line) } ?: V3()
                    val rotation = values["rotation"]?.let { parseVec3(it, line, angles = true) } ?: V3()
                    pushTransform(AssemblyFrames.joint(anchor, pivot, rotation), bodyOrThrow())
                }
                "path" -> {
                    val closed = asBool(optional("closed", false), line)
                    val follow = asBool(optional("follow", false), line)
                    val count = amount("count", (if (closed) 3 else 2)..64)
                    if (asDouble(param("count"), line) != count.toDouble()) {
                        throw CodeCadException("path 的 count 必须为整数", line)
                    }
                    val input = param("points")
                    if (input !is List<*> || input.size !in 2..256) {
                        throw CodeCadException("path 需要 2..256 个三维路径点 [[x,y,z],...]", line)
                    }
                    val points = input.map { step(line); parseVec3(it, line) }
                    val body = bodyOrThrow()
                    AssemblyFrames.stations(currentMat(), points, count, closed, follow, line).forEachIndexed { i, m ->
                        step(line)
                        pushTransform(m, body, i)
                    }
                }
                "hang" -> {
                    val body = bodyOrThrow()
                    val frame = AssemblyFrames.upright(currentMat(), parseVec3(param("point"), line))
                    val drop = dim("drop")
                    val radius = posDim(optional("radius", .018), line)
                    val cord = MeshPrimitives.cylinder(radius, radius, drop, 8)
                    emitShape(cord, line, transform = frame * Mat4.translate(0f, -drop/2, 0f))
                    val start = collector.partCount
                    val joint = frame * Mat4.translate(0f, -drop, 0f)
                    pushTransform(joint, body, world = true)
                    val bounds = collector.boundsFrom(start) ?: throw CodeCadException("hang 内需要被悬挂的实体", line)
                    collector.moveY(start, joint.m[13] - bounds.max.y)
                }
                "translate" -> {
                    requireArgs(cmd.name, args, 3, 3, line)
                    val m = Mat4.translate(asPosFloat(args[0], line), asPosFloat(args[1], line), asPosFloat(args[2], line))
                    pushTransform(m, bodyOrThrow())
                }
                "rotate" -> {
                    requireArgs(cmd.name, args, 3, 3, line)
                    val m = Mat4.rotateEulerDeg(asAngleFloat(args[0], line), asAngleFloat(args[1], line), asAngleFloat(args[2], line))
                    pushTransform(m, bodyOrThrow())
                }
                "scale" -> {
                    requireArgs(cmd.name, args, 1, 3, line)
                    val sx = asNonZeroScale(args[0], line)
                    val sy = if (args.size == 3) asNonZeroScale(args[1], line) else sx
                    val sz = if (args.size == 3) asNonZeroScale(args[2], line) else sx
                    pushTransform(Mat4.scale(sx, sy, sz), bodyOrThrow())
                }
                "mirror" -> {
                    requireArgs(cmd.name, args, 1, 2, line)
                    val pivot = if (args.size == 2) asDouble(args[1], line).toFloat() else 0f
                    val axis = (args[0] as? String ?: throw CodeCadException("mirror 参数应为 \"x\" 或 \"z\"", line)).lowercase()
                    val body = bodyOrThrow()
                    // Render original once, then mirrored copy along selected axis
                    pushTransform(Mat4.identity(), body)
                    val m = when (axis) {
                        "x" -> Mat4.translate(2f * pivot, 0f, 0f) * Mat4.scale(-1f, 1f, 1f)
                        "z" -> Mat4.translate(0f, 0f, 2f * pivot) * Mat4.scale(1f, 1f, -1f)
                        else -> throw CodeCadException("mirror 仅支持 \"x\" 或 \"z\"", line)
                    }
                    pushTransform(m, body)
                }
                "along", "beam" -> {
                    val start = parseVec3(param("start"), line)
                    val end = parseVec3(param("end"), line)
                    val delta = end + start * -1f
                    val length = sqrt(delta.x * delta.x + delta.y * delta.y + delta.z * delta.z)
                    if (length < 1e-5f) throw degenerateSpan(cmd.name, start, end, line)
                    if (cmd.name == "along") {
                        val count = amount("count", 2..64)
                        if (asDouble(param("count"), line) != count.toDouble()) {
                            throw CodeCadException("along 的 count 必须为 2..64 的整数", line)
                        }
                        val body = bodyOrThrow()
                        for (i in 0 until count) {
                            step(line)
                            val p = if (i == count - 1) end else start + delta * (i.toFloat() / (count - 1))
                            pushTransform(Mat4.translate(p.x, p.y, p.z), body, i)
                        }
                    } else {
                        val overlap = asDouble(optional("overlap", 0.0), line)
                        if (overlap < 0 || length + 2 * overlap > 24.0) {
                            throw CodeCadException("beam 的 overlap 不得为负，两端延伸后总长须 ≤ 24", line)
                        }
                        emitShape(MeshPrimitives.beam(start, end, dim("width"), dim("depth"), overlap.toFloat()), line)
                    }
                }
                "radial" -> {
                    requireArgs(cmd.name, args, 2, 2, line)
                    val count = asDouble(args[0], line).roundToInt()
                    if (count !in 1..64) throw CodeCadException("radial 数量必须在 1..64 之间", line)
                    val radius = asPosFloat(args[1], line)
                    val body = bodyOrThrow()
                    for (i in 0 until count) {
                        step(line)
                        val angleDeg = 360f * i / count.toFloat()
                        val m = Mat4.rotateEulerDeg(0f, angleDeg, 0f) * Mat4.translate(radius, 0f, 0f)
                        pushTransform(m, body, i)
                    }
                }
                "material" -> {
                    val nextBrush = brush(args, line)
                    if (cmd.body != null) {
                        matStack.add(currentMat())
                        brushStack.add(nextBrush)
                        try {
                            execBlock(cmd.body, Scope(scope), depth + 1)
                        } finally {
                            matStack.removeAt(matStack.lastIndex)
                            brushStack.removeAt(brushStack.lastIndex)
                        }
                    } else {
                        brushStack[brushStack.lastIndex] = nextBrush
                    }
                }
                "box" -> {
                    requireArgs(cmd.name, args, 3, 3, line)
                    emitShape(MeshPrimitives.box(posDim(args[0], line), posDim(args[1], line), posDim(args[2], line)), line)
                }
                "cylinder" -> {
                    requireArgs(cmd.name, args, 2, 4, line)
                    val (rb, rt, h, segs) = when (args.size) {
                        2 -> listOf(posDim(args[0], line), posDim(args[0], line), posDim(args[1], line), 24f)
                        3 -> {
                            val c = asDouble(args[2], line)
                            if ((cylinderSegments || cmd.args[2].first == "segs") && c >= 6.0 && c == floor(c)) {
                                usedCylinderSegments = cylinderSegments
                                val r = posDim(args[0], line)
                                listOf(r, r, posDim(args[1], line), c.toFloat())
                            } else {
                                listOf(nonNegDim(args[0], line), nonNegDim(args[1], line), posDim(args[2], line), 24f)
                            }
                        }
                        else -> listOf(nonNegDim(args[0], line), nonNegDim(args[1], line), posDim(args[2], line), asDouble(args[3], line).toFloat())
                    }
                    if (rb < 1e-4f && rt < 1e-4f) throw CodeCadException("cylinder 上下半径不能同时为 0", line)
                    emitShape(MeshPrimitives.cylinder(rb, rt, h, segs.roundToInt()), line)
                }
                "frustum" -> {
                    val rb = nonNegDim(param("rb"), line)
                    val rt = nonNegDim(param("rt"), line)
                    val h = dim("h")
                    val segs = optAmount("segs", 24, 3..64)
                    if (rb < 1e-4f && rt < 1e-4f) throw CodeCadException("frustum 上下半径不能同时为 0", line)
                    emitShape(MeshPrimitives.cylinder(rb, rt, h, segs), line)
                }
                "cone" -> {
                    requireArgs(cmd.name, args, 2, 3, line)
                    val r = posDim(args[0], line)
                    val h = posDim(args[1], line)
                    val segs = if (args.size == 3) asDouble(args[2], line).roundToInt() else 24
                    emitShape(MeshPrimitives.cone(r, h, segs), line)
                }
                "sphere" -> {
                    requireArgs(cmd.name, args, 1, 2, line)
                    val r = posDim(args[0], line)
                    val segs = if (args.size == 2) asDouble(args[1], line).roundToInt() else 20
                    emitShape(MeshPrimitives.sphere(r, segs), line)
                }
                "torus" -> {
                    requireArgs(cmd.name, args, 2, 3, line)
                    val majorR = posDim(args[0], line)
                    val minorR = posDim(args[1], line)
                    val segs = if (args.size == 3) asDouble(args[2], line).roundToInt() else 28
                    emitShape(MeshPrimitives.torus(majorR, minorR, segs), line)
                }
                "facet" -> emitShape(SectionLoft.facet(
                    parseVec3(param("a"), line), parseVec3(param("b"), line), parseVec3(param("c"), line),
                    posDim(optional("thickness", .006), line), line), line)
                "loft" -> {
                    val sections = param("sections")
                    if (sections !is List<*> || sections.size !in 2..32) {
                        throw CodeCadException("loft 需要 2..32 个平行截面，每个截面是一圈三维点", line)
                    }
                    val rings = sections.mapIndexed { i, section ->
                        if (section !is List<*> || section.size !in 3..64) {
                            throw CodeCadException("loft 第 ${i+1} 个截面需要 3..64 个三维点", line)
                        }
                        section.map { step(line); parseVec3(it, line) }
                    }
                    emitShape(SectionLoft.build(rings, line), line)
                }
                "extrude" -> {
                    requireArgs(cmd.name, args, 2, 2, line)
                    val pts = parseVec2List(args[0], line)
                    val depthVal = posDim(args[1], line)
                    emitShape(MeshPrimitives.extrude(pts, depthVal), line)
                }
                "lathe" -> {
                    val prof = parseVec2List(param("profile"), line)
                    val segs = asDouble(optional("segs", 24.0), line).roundToInt().coerceIn(6, 64)
                    val open = asBool(optional("open", false), line)
                    val thickness = nonNegDim(optional("thickness", 0.0), line)
                    emitShape(MeshPrimitives.lathe(prof, segs, open, thickness), line)
                }
                "tube" -> {
                    requireArgs(cmd.name, args, 2, 3, line)
                    val pts = parseVec3List(args[0], line)
                    val r = posDim(args[1], line)
                    val segs = if (args.size == 3) asDouble(args[2], line).roundToInt() else 16
                    emitShape(MeshPrimitives.tube(pts, r, segs), line)
                }
                else -> throw CodeCadException("未知建模命令 '${cmd.name}'", line)
            }
        }

        private fun emitShape(
            raw: RawGeometry, line: Int, brush: MaterialBrush = currentBrush(), transform: Mat4 = currentMat()
        ) {
            collector.emit(raw, transform, brush.shade, brush.color, brush.emissive, line, floatingDepth > 0)
        }

        private fun degenerateSpan(name: String, start: V3, end: V3, line: Int) =
            CodeCadException("$name 的 start、end 应为两个不同的点，实际 start=$start，end=$end，长度小于 0.00001m", line)

        private fun evalExpr(expr: Expr, scope: Scope): Any = when (expr) {
            is Expr.Num -> expr.value
            is Expr.Str -> expr.value
            is Expr.Bool -> expr.value
            is Expr.Var -> scope.get(expr.name, expr.line)
            is Expr.Arr -> expr.items.map { evalExpr(it, scope) }
            is Expr.Index -> {
                step(expr.line)
                val array = evalExpr(expr.array, scope) as? List<*>
                    ?: throw CodeCadException("只能对数组使用 [索引]", expr.line)
                val index = asDouble(evalExpr(expr.index, scope), expr.line)
                if (index != floor(index)) throw CodeCadException("数组索引必须为整数，当前 $index", expr.line)
                if (index < 0 || index >= array.size) {
                    throw CodeCadException("数组索引 $index 越界，长度为 ${array.size}，索引从 0 开始", expr.line)
                }
                array[index.toInt()]!!
            }
            is Expr.Prop -> {
                step(expr.line)
                val array = evalExpr(expr.target, scope) as? List<*>
                    ?: throw CodeCadException("只能对三维点/数组访问 .${expr.field}", expr.line)
                if (expr.field == "length" || expr.field == "size") array.size.toDouble() else {
                    val idx = when (expr.field) {
                        "x", "r" -> 0
                        "y", "g" -> 1
                        "z", "b" -> 2
                        else -> throw CodeCadException("不支持的属性 '.${expr.field}'（可用 .x / .y / .z / .length）", expr.line)
                    }
                    if (idx >= array.size) throw CodeCadException("数组长度 ${array.size} 不足以读取 .${expr.field}", expr.line)
                    array[idx]!!
                }
            }
            is Expr.Unary -> {
                val v = evalExpr(expr.inner, scope)
                when (expr.op) {
                    "-" -> -asDouble(v, expr.line)
                    "!" -> !asBool(v, expr.line)
                    else -> throw CodeCadException("未知一元运算符 '${expr.op}'", expr.line)
                }
            }
            is Expr.Binary -> {
                if (expr.op == "&&") {
                    asBool(evalExpr(expr.left, scope), expr.line) && asBool(evalExpr(expr.right, scope), expr.line)
                } else if (expr.op == "||") {
                    asBool(evalExpr(expr.left, scope), expr.line) || asBool(evalExpr(expr.right, scope), expr.line)
                } else {
                    val l = evalExpr(expr.left, scope)
                    val r = evalExpr(expr.right, scope)
                    when (expr.op) {
                        "+" -> if (l is List<*> && r is List<*>) {
                            joinArrays(l,r,expr.line)
                        } else asDouble(l, expr.line) + asDouble(r, expr.line)
                        "-" -> asDouble(l, expr.line) - asDouble(r, expr.line)
                        "*" -> asDouble(l, expr.line) * asDouble(r, expr.line)
                        "/" -> {
                            val d = asDouble(r, expr.line)
                            if (abs(d) < 1e-12) throw CodeCadException("除以 0", expr.line)
                            asDouble(l, expr.line) / d
                        }
                        "%" -> {
                            val d = asDouble(r, expr.line)
                            if (abs(d) < 1e-12) throw CodeCadException("取模除数为 0", expr.line)
                            asDouble(l, expr.line) % d
                        }
                        "<" -> asDouble(l, expr.line) < asDouble(r, expr.line)
                        "<=" -> asDouble(l, expr.line) <= asDouble(r, expr.line)
                        ">" -> asDouble(l, expr.line) > asDouble(r, expr.line)
                        ">=" -> asDouble(l, expr.line) >= asDouble(r, expr.line)
                        "==" -> l == r
                        "!=" -> l != r
                        else -> throw CodeCadException("未知二元运算符 '${expr.op}'", expr.line)
                    }
                }
            }
            is Expr.Ternary -> if (asBool(evalExpr(expr.cond, scope), expr.line)) {
                evalExpr(expr.thenExpr, scope)
            } else {
                evalExpr(expr.elseExpr, scope)
            }
            is Expr.Call -> evalFunc(expr.name, expr.args.map { evalExpr(it, scope) }, expr.line)
        }

        private fun brush(args: List<Any>, line: Int): MaterialBrush {
            if (args.size == 1 && args.first() is MaterialBrush) return args.first() as MaterialBrush
            requireArgs("material", args, 3, 4, line)
            val rgb = V3(asUnitFloat(args[0], line, "color.r"), asUnitFloat(args[1], line, "color.g"),
                asUnitFloat(args[2], line, "color.b"))
            val emission = if (args.size == 4) asUnitFloat(args[3], line, "emissive") else 0f
            return MaterialBrush(.85f, rgb, emission)
        }

        private fun joinArrays(left: List<*>, right: List<*>, line: Int): List<*> {
            if (left.size + right.size > 4096) throw CodeCadException("数组拼接上限为 4096 项",line)
            return left + right
        }

        private fun evalFunc(name: String, args: List<Any>, line: Int): Any = when (name) {
            "offset" -> {
                requireArgs(name, args, 4, 4, line)
                val point = parseVec3(args[0], line)
                listOf(point.x, point.y, point.z).mapIndexed { i, coordinate ->
                    val value = coordinate.toDouble() + asDouble(args[i+1], line)
                    asPosFloat(value, line)
                    value
                }
            }
            "material" -> brush(args, line)
            "atan2" -> {
                requireArgs(name, args, 2, 2, line)
                kotlin.math.atan2(asDouble(args[0], line), asDouble(args[1], line))
            }
            "sin" -> { requireArgs(name, args, 1, 1, line); sin(asDouble(args[0], line)) }
            "cos" -> { requireArgs(name, args, 1, 1, line); cos(asDouble(args[0], line)) }
            "tan" -> { requireArgs(name, args, 1, 1, line); tan(asDouble(args[0], line)) }
            "abs" -> { requireArgs(name, args, 1, 1, line); abs(asDouble(args[0], line)) }
            "sqrt" -> {
                requireArgs(name, args, 1, 1, line)
                val v = asDouble(args[0], line)
                if (v < 0.0) throw CodeCadException("sqrt 参数不能为负", line)
                sqrt(v)
            }
            "floor" -> { requireArgs(name, args, 1, 1, line); floor(asDouble(args[0], line)) }
            "ceil" -> { requireArgs(name, args, 1, 1, line); ceil(asDouble(args[0], line)) }
            "min" -> { requireArgs(name, args, 2, 2, line); min(asDouble(args[0], line), asDouble(args[1], line)) }
            "max" -> { requireArgs(name, args, 2, 2, line); max(asDouble(args[0], line), asDouble(args[1], line)) }
            "pow" -> { requireArgs(name, args, 2, 2, line); asDouble(args[0], line).pow(asDouble(args[1], line)) }
            "clamp" -> {
                requireArgs(name, args, 3, 3, line)
                asDouble(args[0], line).coerceIn(asDouble(args[1], line), asDouble(args[2], line))
            }
            "rad", "radians" -> { requireArgs(name, args, 1, 1, line); Math.toRadians(asDouble(args[0], line)) }
            "deg", "degrees" -> { requireArgs(name, args, 1, 1, line); Math.toDegrees(asDouble(args[0], line)) }
            "append", "push" -> {
                requireArgs(name, args, 2, 2, line)
                val base = args[0] as? List<*> ?: throw CodeCadException("$name 第一个参数应为数组", line)
                joinArrays(base,listOf(args[1]),line)
            }
            else -> throw CodeCadException("未知函数 '$name'", line)
        }

        private fun requireArgs(name: String, args: List<Any>, min: Int, max: Int, line: Int) {
            if (args.size !in min..max) {
                throw CodeCadException("'$name' 需要 $min..$max 个参数（当前 ${args.size} 个）", line)
            }
        }

        private fun asDouble(v: Any, line: Int): Double {
            val d = (v as? Number)?.toDouble() ?: throw CodeCadException("需要数值参数", line)
            if (!d.isFinite()) throw CodeCadException("数值不能为 NaN 或 Infinity", line)
            return d
        }

        private fun asBool(v: Any, line: Int): Boolean = when (v) {
            is Boolean -> v
            is Number -> v.toDouble() != 0.0
            else -> throw CodeCadException("需要布尔条件", line)
        }

        private fun asPosFloat(v: Any, line: Int): Float = asDouble(v, line).toFloat().also {
            if (abs(it) > 50f) throw CodeCadException("尺寸或平移值过大 ($it)", line)
        }

        private fun asAngleFloat(v: Any, line: Int): Float = asDouble(v, line).toFloat().also {
            if (abs(it) > 3600f) throw CodeCadException("旋转角度过大 ($it)", line)
        }

        private fun asNonZeroScale(v: Any, line: Int): Float {
            val s = asPosFloat(v, line)
            if (abs(s) < 1e-4f) throw CodeCadException("scale 不能为 0", line)
            return s
        }

        private fun asUnitFloat(v: Any, line: Int, label: String): Float {
            val f = asDouble(v, line).toFloat()
            if (f !in 0f..1f) throw CodeCadException("$label 必须在 0..1 范围内", line)
            return f
        }

        private fun posDim(v: Any, line: Int): Float {
            val d = asDouble(v, line).toFloat()
            if (d <= 0f || d > 24f) throw CodeCadException("几何尺寸必须在 (0, 24] 范围内（当前 $d）", line)
            return d
        }

        private fun nonNegDim(v: Any, line: Int): Float {
            val d = asDouble(v, line).toFloat()
            if (d < 0f || d > 24f) throw CodeCadException("半径不能为负或大于 24（当前 $d）", line)
            return d
        }

        private fun parseOpenings(v: Any, width: Float, height: Float, line: Int): List<MeshPrimitives.Opening> {
            if (v !is List<*> || v.size !in 1..16) {
                throw CodeCadException("panel 的 openings 应为 1..16 个开口 [[中心x,底y,宽,高],...]", line)
            }
            val holes = mutableListOf<MeshPrimitives.Opening>()
            for ((index, entry) in v.withIndex()) {
                val label = "panel 第 ${index + 1} 个开口"
                if (entry !is List<*> || entry.size != 4) {
                    throw CodeCadException("$label 应为 [中心x,底y,宽,高]", line)
                }
                val x = asPosFloat(entry[0]!!, line)
                val y = asPosFloat(entry[1]!!, line) + 0f // A negative zero must share the floor grid line.
                val half = posDim(entry[2]!!, line) / 2
                val top = y + posDim(entry[3]!!, line)
                val hole = MeshPrimitives.Opening(x-half, x+half, y, top)
                if (hole.left <= -width/2 || hole.right >= width/2 || y < 0 || top >= height ||
                    hole.left >= hole.right || top <= y) {
                    throw CodeCadException("$label 须在板内，左右及顶部要留边，底部可为 0", line)
                }
                val conflict = holes.indexOfFirst {
                    it.right >= hole.left && it.left <= hole.right && it.top >= y && it.bottom <= top
                }
                if (conflict >= 0) throw CodeCadException("$label 与第 ${conflict + 1} 个开口重叠或接触", line)
                holes += hole
            }
            return holes
        }

        private fun parseVec2List(v: Any, line: Int): List<Pair<Float, Float>> {
            val list = v as? List<*> ?: throw CodeCadException("需要二维点数组 [[x, y], ...]", line)
            return list.map { item ->
                val pair = item as? List<*> ?: throw CodeCadException("二维点格式应为 [x, y]", line)
                if (pair.size != 2) throw CodeCadException("二维点需要 2 个坐标", line)
                asPosFloat(pair[0]!!, line) to asPosFloat(pair[1]!!, line)
            }
        }

        private fun parseVec3(v: Any?, line: Int, angles: Boolean = false): V3 {
            val tri = v as? List<*> ?: throw CodeCadException("三维点格式应为 [x, y, z]", line)
            if (tri.size != 3) throw CodeCadException("三维点需要 3 个坐标 [x, y, z]", line)
            fun component(i: Int) = if (angles) asAngleFloat(tri[i]!!, line) else asPosFloat(tri[i]!!, line)
            return V3(component(0), component(1), component(2))
        }

        private fun parseVec3List(v: Any, line: Int): List<V3> {
            val list = v as? List<*> ?: throw CodeCadException("需要三维点数组 [[x, y, z], ...]", line)
            return list.map { parseVec3(it, line) }
        }
    }

    fun compile(code: String): CompileReport = compile(code, MeshBudget())

    private fun compile(code: String, budget: MeshBudget, generated: Boolean = false): CompileReport {
        if (code.length > 64_000) throw CodeCadException("建模代码长度超限")
        val startNanos = System.nanoTime()
        val tokens = tokenize(code)
        return try {
            Evaluator(budget, generated, generated || code.startsWith(CYLINDER_HEADER))
                .run(Parser(tokens, generated).parseProgram(), startNanos)
        } catch (_: StackOverflowError) {
            throw CodeCadException("表达式或代码块嵌套过深")
        }
    }

    fun compileToModel(title: String, code: String): Pair<Model.CodeMesh, CompileReport> =
        compileToModel(title, code, MeshBudget())

    internal fun compileToModel(title: String, code: String, budget: MeshBudget): Pair<Model.CodeMesh, CompileReport> =
        modelReport(title, code, compile(code, budget))

    // Only normalize newly generated source. A sibling translation establishes the local
    // centre, and the mirrored placement must reuse that exact variable plus an offset.
    private fun explicitPivots(code: String): String {
        if ("mirror" !in code || code.length > 64_000) return code
        val edits = sortedMapOf<Int,String>()
        fun visit(block: List<Stmt>, inherited: Map<Int,String> = emptyMap()) {
            val anchors = inherited.toMutableMap()
            for (s in block) when (s) {
                is Stmt.ForRange -> visit(s.body)
                is Stmt.ForItems -> visit(s.body)
                is Stmt.IfStmt -> { visit(s.thenBranch); visit(s.elseBranch) }
                is Stmt.Assign -> anchors.values.removeAll { it == s.name }
                is Stmt.VarDecl -> anchors.values.removeAll { it == s.name }
                is Stmt.Command -> {
                    val body = s.body ?: continue
                    if (s.name == "translate") {
                        for (axis in listOf(0,2)) {
                            val coordinate = s.args.getOrNull(axis)?.second as? Expr.Var
                            if (coordinate != null) anchors[axis] = coordinate.name
                        }
                    }
                    if (s.name != "mirror") {
                        visit(body)
                        continue
                    }
                    visit(body, anchors)
                    if (s.args.size != 1 || s.closeOffset < 0) continue
                    val axis = when ((s.args.single().second as? Expr.Str)?.value) {
                        "x" -> 0
                        "z" -> 2
                        else -> continue
                    }
                    val center = anchors[axis] ?: continue
                    val placement = body.filterNot { it is Stmt.VarDecl }.singleOrNull() as? Stmt.Command ?: continue
                    if (placement.name != "translate") continue
                    val lets = body.filterIsInstance<Stmt.VarDecl>()
                    if (lets.any { it.name == center }) continue
                    val arg = placement.args.getOrNull(axis)?.second ?: continue
                    var expr = lets.firstOrNull { it.name == (arg as? Expr.Var)?.name }?.expr ?: arg
                    if (expr !is Expr.Binary) continue
                    while (expr is Expr.Binary && (expr.op == "+" || expr.op == "-")) expr = expr.left
                    if ((expr as? Expr.Var)?.name == center) edits[s.closeOffset] = center
                }
            }
        }
        try {
            visit(Parser(tokenize(code), true).parseProgram())
        } catch (_: StackOverflowError) {
            throw CodeCadException("表达式或代码块嵌套过深")
        }
        if (edits.isEmpty()) return code
        return buildString {
            var start = 0
            for ((at, name) in edits) {
                append(code,start,at).append(", ").append(name)
                start = at
            }
            append(code,start,code.length)
        }
    }

    /** Require unambiguous generation without changing the three-argument frusta in saved scripts. */
    internal fun compileGeneratedToModel(
        title: String, code: String, budget: MeshBudget = MeshBudget()
    ): Pair<Model.CodeMesh, CompileReport> {
        val normalized = explicitPivots(code)
        return modelReport(title, normalized, compile(normalized, budget, generated = true))
    }

    private fun modelReport(title: String, code: String, report: CompileReport): Pair<Model.CodeMesh, CompileReport> {
        val source = if (report.usedCylinderSegments && !code.startsWith(CYLINDER_HEADER)) {
            "$CYLINDER_HEADER\n$code"
        } else code
        if (source.length > 64_000) throw CodeCadException("建模代码长度超限")
        return Model.CodeMesh(title, source, report.parts, report.emissionBounds) to report
    }
}
