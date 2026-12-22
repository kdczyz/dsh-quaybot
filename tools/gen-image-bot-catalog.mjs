import fs from 'node:fs';
import path from 'node:path';
// 与 Desktop/Image-bot 当前内置形象保持同步：SHAPES（sphere/star）+ gallery（ghost/guardian/neko/orbiter/spark）。
// 运行前先把 Image-bot 的 gallery/*.json 与 shapes.ts 的两条 definition 同步到该目录。
const gal = process.env.IMAGE_BOT_GALLERY || '/home/ubuntu/Desktop/Quay/assets/image-bot-gallery';
const out = '/home/ubuntu/Desktop/Quay/app/src/main/java/com/dsh/remote/ui/screens/chat/BotAvatarCatalog.kt';
const items = [];
for (const f of fs.readdirSync(gal).filter(x=>x.endsWith('.json'))) {
  const d = JSON.parse(fs.readFileSync(path.join(gal,f),'utf8'));
  if (d && d.version===1 && d.body && d.eyes && d.id) items.push(d);
}
items.sort((a,b)=>a.id.localeCompare(b.id));
const kstr = (j)=> '"""'+JSON.stringify(j,null,2).replace(/\$/g,"${'$'}")+'"""';
let s='';
s+='package com.dsh.remote.ui.screens.chat\n\n';
s+='// AUTO-GENERATED from Desktop/Image-bot built-in avatars (Avatar Forge, MIT): SHAPES + gallery.\n';
s+='// Same v1 contract as open-bot-avatar: body.path in 0..100 + eyes{x,y,spacing,scale}.\n';
s+='// Regenerate with tools/gen-image-bot-catalog.mjs.\n';
s+='internal object BotAvatarCatalog {\n\n';
s+='    data class Item(val id: String, val name: String, val json: String)\n\n';
s+='    const val DEFAULT_ID: String = "shape-sphere"\n';
s+='    const val DEFAULT_COLOR: String = "#ff8a1f"\n';
s+='    const val DEFAULT_EYE_COLOR: String = "#1b1b1b"\n\n';
s+='    val items: List<Item> = listOf(\n';
for (const d of items) {
  s+='        Item(\n';
  s+='            id = '+JSON.stringify(d.id)+',\n';
  s+='            name = '+JSON.stringify(d.name)+',\n';
  s+='            json = '+kstr(d)+',\n';
  s+='        ),\n';
}
s+='    )\n\n';
s+='    val byId: Map<String, Item> = items.associateBy { it.id }\n\n';
s+='    fun default(): Item = byId[DEFAULT_ID] ?: items.first()\n\n';
s+='    fun nameOf(id: String): String = byId[id]?.name ?: "自定义形象"\n';
s+='}\n';
fs.writeFileSync(out,s);
console.log('items:', items.length, items.map(i=>i.id).join(','));
