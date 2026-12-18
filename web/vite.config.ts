import react from '@vitejs/plugin-react'
import { createHash } from 'node:crypto'
import postcss from 'postcss'
import { defineConfig, type Plugin } from 'vite'

/**
 * Astryx ships one precompiled CSS file with the atomic StyleX classes of all its components.
 * StyleX writes every class name literally into the component code, so a rule whose classes
 * appear in none of our built JS can never match: drop it. Rules without such classes stay.
 */
function dropUnusedAstryxCss(): Plugin {
  const atomic = /\.(x[a-z0-9]{4,9})\b/g
  return {
    name: 'drop-unused-astryx-css',
    apply: 'build',
    enforce: 'post',
    generateBundle(_, bundle) {
      const renamed: [string, string][] = []
      if (process.env.KEEP_ALL_CSS) return
      const used = new Set<string>()
      for (const f of Object.values(bundle)) if (f.type === 'chunk') for (const m of f.code.matchAll(/\bx[a-z0-9]{4,9}\b/g)) used.add(m[0])
      for (const f of Object.values(bundle)) {
        if (f.type !== 'asset' || !f.fileName.endsWith('.css')) continue
        const root = postcss.parse(String(f.source))
        root.walkRules(rule => {
          const keep = rule.selectors.filter(sel => [...sel.matchAll(atomic)].every(m => used.has(m[1])))
          if (!keep.length) rule.remove()
          else if (keep.length !== rule.selectors.length) rule.selectors = keep
        })
        root.walkAtRules(a => { if (a.nodes?.length === 0) a.remove() })
        f.source = root.toString()
        // Assets are cached as immutable, so the name must follow the new content.
        const old = f.fileName
        const name = old.replace(/-[\w-]{8}\.css$/, `-${createHash('sha256').update(f.source).digest('base64url').slice(0, 8)}.css`)
        if (name === old) continue
        const source = f.source
        delete bundle[old]
        this.emitFile({ type: 'asset', fileName: name, source })
        renamed.push([old, name])
      }
      for (const o of Object.values(bundle)) for (const [old, name] of renamed) {
        if (o.type === 'chunk') o.code = o.code.replaceAll(old, name)
        else if (typeof o.source === 'string') o.source = o.source.replaceAll(old, name)
      }
    },
  }
}

export default defineConfig({
  plugins: [react(), dropUnusedAstryxCss()],
  server: { proxy: { '/api': { target: 'http://localhost:8790', ws: true } } },
})
