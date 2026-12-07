#!/usr/bin/env python3
"""Convert Swagger 1.x (io.swagger.annotations) to OpenAPI 3 (io.swagger.v3.oas.annotations) and
javax.ws.rs to jakarta.ws.rs in Java sources, in place. Byte-for-byte otherwise (line endings kept).

Usage: swagger3.py FILE...
"""
import re
import sys

JAXRS_PARAM = re.compile(r'@(PathParam|QueryParam|FormParam|HeaderParam|CookieParam|MatrixParam|BeanParam)\b')


def match_paren(s, i):
    """s[i] is '(' ; return index of the matching ')'. Skips string/char literals."""
    depth, j, quote = 0, i, None
    while j < len(s):
        c = s[j]
        if quote:
            if c == '\\':
                j += 2
                continue
            if c == quote:
                quote = None
        elif c in '"\'':
            quote = c
        elif c in '({':
            depth += 1
        elif c in ')}':
            depth -= 1
            if depth == 0:
                return j
        j += 1
    raise ValueError('unbalanced annotation at %d' % i)


def split_top(body):
    """Split annotation arguments on top-level commas."""
    parts, depth, quote, cur, j = [], 0, None, '', 0
    while j < len(body):
        c = body[j]
        if quote:
            cur += c
            if c == '\\':
                cur += body[j + 1]
                j += 2
                continue
            if c == quote:
                quote = None
        elif c in '"\'':
            quote = c
            cur += c
        elif c in '({':
            depth += 1
            cur += c
        elif c in ')}':
            depth -= 1
            cur += c
        elif c == ',' and depth == 0:
            parts.append(cur)
            cur = ''
        else:
            cur += c
        j += 1
    if cur.strip():
        parts.append(cur)
    return parts


def parse_args(body):
    args = {}
    for p in split_top(body):
        m = re.match(r'\s*([A-Za-z]+)\s*=\s*(.*\S)\s*$', p, re.S)
        if m:
            args[m.group(1)] = m.group(2)
        elif p.strip():
            args['value'] = p.strip()
    return args


def str_list(expr):
    """'"a"' or '{ "a", "b" }' -> ['"a"', '"b"']"""
    expr = expr.strip()
    if expr.startswith('{'):
        return [x.strip() for x in split_top(expr[1:-1]) if x.strip()]
    return [expr]


def content_for(cls_expr):
    return '@Content(schema = @Schema(implementation = %s))' % cls_expr.strip()


def conv_api_response(a):
    out = ['responseCode = "%s"' % a.get('code', '200').strip().strip('"')]
    if 'message' in a:
        out.append('description = %s' % a['message'])
    else:
        out.append('description = "Success"')
    if 'response' in a:
        out.append('content = ' + content_for(a['response']))
    return '@ApiResponse(%s)' % ', '.join(out)


def convert(src):
    used = set()
    out, i = [], 0
    pat = re.compile(r'@(Api|ApiOperation|ApiParam|ApiResponses|ApiResponse|ApiModel|ApiModelProperty|ApiImplicitParams|ApiImplicitParam)\b')
    while True:
        m = pat.search(src, i)
        if not m:
            out.append(src[i:])
            break
        out.append(src[i:m.start()])
        name = m.group(1)
        j = m.end()
        ws = re.match(r'\s*', src[j:]).end()
        if j + ws < len(src) and src[j + ws] == '(':
            e = match_paren(src, j + ws)
            body = src[j + ws + 1:e]
            end = e + 1
        else:
            body, end = '', j
        a = parse_args(body)

        if name == 'Api':
            tags = str_list(a.get('tags', a.get('value', '""')))
            indent = re.search(r'[^\n]*$', ''.join(out)).group(0)
            indent = re.match(r'\s*', indent).group(0)
            rep = ('\n' + indent).join('@Tag(name = %s)' % t for t in tags)
            used.add('Tag')
        elif name == 'ApiOperation':
            parts = ['summary = %s' % a['value']] if 'value' in a else []
            if 'notes' in a:
                parts.append('description = %s' % a['notes'])
            if a.get('hidden', '').strip() == 'true':
                parts.append('hidden = true')
            if 'response' in a:
                parts.append('responses = { @ApiResponse(responseCode = "200", description = "Success", content = %s) }'
                             % content_for(a['response']))
                used.update(['ApiResponse', 'Content', 'Schema'])
            rep = '@Operation(%s)' % ', '.join(parts)
            used.add('Operation')
        elif name == 'ApiResponses':
            inner = a.get('value', '')
            rep = '@ApiResponses(value = %s)' % convert_inner(inner, used)
            used.add('ApiResponses')
        elif name == 'ApiResponse':
            rep = conv_api_response(a)
            used.add('ApiResponse')
            if 'response' in a:
                used.update(['Content', 'Schema'])
        elif name == 'ApiParam':
            # Is this a JAX-RS parameter (@PathParam etc.) or the request body? Look at the rest of this parameter
            # declaration on the same line(s), up to the next top-level ',' or ')'.
            line_start = src.rfind('\n', 0, m.start()) + 1
            line_end = src.find('\n', end)
            decl = src[line_start:line_end if line_end != -1 else len(src)]
            parts = []
            if 'value' in a:
                parts.append('description = %s' % a['value'])
            if a.get('required', '').strip() == 'true':
                parts.append('required = true')
            if a.get('hidden', '').strip() == 'true':
                parts.append('hidden = true')
            if JAXRS_PARAM.search(decl) or a.get('hidden', '').strip() == 'true':
                if 'defaultValue' in a:
                    parts.append('schema = @Schema(defaultValue = %s)' % a['defaultValue'])
                    used.add('Schema')
                rep = '@Parameter(%s)' % ', '.join(parts)
                used.add('Parameter')
            else:
                rep = '@RequestBody(%s)' % ', '.join(parts)
                used.add('RequestBody')
        elif name == 'ApiModel':
            parts = []
            if 'value' in a:
                parts.append('title = %s' % a['value'])   # 'name' would rename the schema component
            if 'description' in a:
                parts.append('description = %s' % a['description'])
            rep = '@Schema(%s)' % ', '.join(parts)
            used.add('Schema')
        elif name == 'ApiModelProperty':
            parts = []
            desc = a.get('value')
            if 'notes' in a:
                desc = '%s + " " + %s' % (desc, a['notes']) if desc else a['notes']
            if desc:
                parts.append('description = %s' % desc)
            if a.get('required', '').strip() == 'true':
                parts.append('requiredMode = Schema.RequiredMode.REQUIRED')
            if 'example' in a:
                parts.append('example = %s' % a['example'])
            if 'allowableValues' in a:
                vals = a['allowableValues'].strip().strip('"').split(',')
                parts.append('allowableValues = { %s }' % ', '.join('"%s"' % v.strip() for v in vals))
            if a.get('hidden', '').strip() == 'true':
                parts.append('hidden = true')
            rep = '@Schema(%s)' % ', '.join(parts)
            used.add('Schema')
        else:  # ApiImplicitParam(s): no direct equivalent; flag for hand conversion
            rep = src[m.start():end]
            print('NOTE: hand-convert %s in this file' % name, file=sys.stderr)
        out.append(rep)
        i = end
    return ''.join(out), used


def convert_inner(expr, used):
    s, u = convert(expr)
    used.update(u)
    return s


IMPORTS = {
    'Tag': 'io.swagger.v3.oas.annotations.tags.Tag',
    'Operation': 'io.swagger.v3.oas.annotations.Operation',
    'Parameter': 'io.swagger.v3.oas.annotations.Parameter',
    'RequestBody': 'io.swagger.v3.oas.annotations.parameters.RequestBody',
    'ApiResponse': 'io.swagger.v3.oas.annotations.responses.ApiResponse',
    'ApiResponses': 'io.swagger.v3.oas.annotations.responses.ApiResponses',
    'Content': 'io.swagger.v3.oas.annotations.media.Content',
    'Schema': 'io.swagger.v3.oas.annotations.media.Schema',
}


def process(path):
    raw = open(path, 'rb').read()
    nl = '\r\n' if b'\r\n' in raw else '\n'
    text = raw.decode('utf-8').replace('\r\n', '\n')
    orig = text
    text = re.sub(r'\bjavax\.ws\.rs\b', 'jakarta.ws.rs', text)
    # strip Swagger 1 imports, remembering where they were
    imp = re.compile(r'^import io\.swagger\.annotations\.[A-Za-z]+;\n', re.M)
    first = imp.search(text)
    anchor = first.start() if first else None
    text = imp.sub('', text)
    body_start = 0
    text, used = convert(text)
    if used:
        lines = ''.join('import %s;\n' % IMPORTS[u] for u in sorted(used, key=lambda k: IMPORTS[k]))
        if anchor is None:  # put after the last import
            last = list(re.finditer(r'^import [^\n]+;\n', text, re.M))[-1]
            anchor = last.end()
        text = text[:anchor] + lines + text[anchor:]
    if text != orig:
        open(path, 'wb').write(text.replace('\n', nl).encode('utf-8'))
        print('converted', path, sorted(used))


if __name__ == '__main__':
    for p in sys.argv[1:]:
        process(p)
