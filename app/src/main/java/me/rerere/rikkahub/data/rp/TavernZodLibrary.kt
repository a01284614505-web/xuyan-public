package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.*

/** Exact verified Zod 4.1.11 MIT CJS dependency closure; only the namespace is public. */
internal object TavernZodLibrary {
    const val PACKAGE = "zod@4.1.11"
    const val INTEGRITY = "sha512-WPsqwxITS2tzx1bzhIKsEs19ABD5vmCVa4xBo2tq/SrV4RNZtfws1EnCWQXM6yh8bD08a1idvkB5MZSBiZsjwg=="
    private val resource: String by lazy {
        val raw = requireNotNull(javaClass.classLoader?.getResourceAsStream("tavern/zod-4.1.11-modules.json")) {
            "Bundled Zod resource unavailable"
        }.bufferedReader(Charsets.UTF_8).use { it.readText() }
        require(raw.length <= 1_000_000)
        val root = Json.parseToJsonElement(raw).jsonObject
        require(root["version"] == JsonPrimitive("4.1.11") && root["integrity"] == JsonPrimitive(INTEGRITY))
        require(root["modules"]?.jsonObject?.size == 70)
        raw
    }
    fun needed(source: String): Boolean = Regex("""\b(?:z|zod|registerMvuSchema|registerVariableSchema)\b""").containsMatchIn(source)
    private fun loadPrelude(publish: String): String = """
        (()=>{
          'use strict';
          const pkg=JSON.parse(${JsonPrimitive(resource)}), sources=pkg.modules, cache=Object.create(null);
          const own=(o,k)=>Object.prototype.hasOwnProperty.call(o,k);
          function load(id){
            if(!own(sources,id))throw Error('Zod local module not found');
            if(own(cache,id))return cache[id].exports;
            const module={exports:{}};cache[id]=module;
            const require=rel=>{
              if(typeof rel!=='string'||!rel.startsWith('.'))throw Error('Only embedded Zod modules');
              const parts=id.split('/');parts.pop();
              for(const part of rel.split('/')){if(part==='.'||!part)continue;if(part==='..'){if(!parts.length)throw Error('Module path');parts.pop();}else parts.push(part);}
              return load(parts.join('/'));
            };
            new Function('exports','module','require',sources[id]).call(module.exports,module.exports,module,require);
            return module.exports;
          }
          const z=load(pkg.entry).z;
          $publish
        })()
    """.trimIndent()
    fun wrap(code: String): String = loadPrelude("Object.defineProperty(globalThis,'__xuyanLocalZod',{value:z,configurable:true}); return ($code);")
    /** Embed only inside a separately authorised isolated browser document; no network/module loader exposed. */
    fun browserScript(): String = loadPrelude("Object.defineProperty(globalThis,'z',{value:z}); Object.defineProperty(globalThis,'zod',{value:z});")
}

/** Local interface substitution, not an HTTP import. Unknown module requests still fail closed. */
internal object TavernSchemaSource {
    private val approved = Regex("""(?m)^\s*import\s*\{\s*registerMvuSchema(?:\s+as\s+([A-Za-z_][A-Za-z0-9_]*))?\s*\}\s*from\s*['"]https://(?:testingcf\.jsdelivr\.net|cdn\.jsdelivr\.net)/gh/StageDog/tavern_resource(?:@[A-Za-z0-9._-]+)?/dist/util/mvu_zod\.js['"]\s*;?""")
    private val localLodash = Regex("""(?m)^\s*import\s+_\s+from\s*['"]lodash['"]\s*;?""")
    private val localZod = Regex("""(?m)^\s*import\s*\{\s*z\s*\}\s*from\s*['"]zod(?:/v4)?['"]\s*;?""")
    private val schemaExport = Regex("""(?m)^([ \t]*)export\s+(const|let)\s+(Schema)\s*=""")
    fun localize(source: String): String {
        var text = approved.replace(source) { m -> m.groupValues[1].takeIf { it.isNotEmpty() }?.let { "const $it = registerMvuSchema;" }.orEmpty() + "\n" }
        text = localLodash.replace(localZod.replace(text, "\n"), "\n")
        return schemaExport.replace(text) { "${it.groupValues[1]}${it.groupValues[2]} ${it.groupValues[3]} =" }
    }
}

/** Shared official Lodash distribution, full callable chain for standard schema transforms. */
internal object TavernLodashLibrary {
    private const val SHA256 = "a9705dfc47c0763380d851ab1801be6f76019f6b67e40e9b873f8b4a0603f7a9"
    private val source by lazy {
        val bytes = requireNotNull(javaClass.classLoader?.getResourceAsStream("tavern/lodash-4.17.21.min.js")) { "Bundled Lodash unavailable" }.use { it.readBytes() }
        require(bytes.size == 73015)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        require(digest == SHA256) { "Bundled Lodash integrity mismatch" }
        bytes.toString(Charsets.UTF_8)
    }
    fun wrap(code: String): String = """
        (()=>{
          const module={exports:{}};
          new Function('module','exports',${JsonPrimitive(source)}).call(module.exports,module,module.exports);
          const lodash=module.exports;
          if(typeof lodash!=='function')throw Error('Local Lodash initialization failed');
          Object.defineProperty(globalThis,'__xuyanLocalLodash',{value:lodash,configurable:true});
          return ($code);
        })()
    """.trimIndent()
}
