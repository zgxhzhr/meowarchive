'use strict';

// 旧版 Java 只替换 __DATA__。复用消费端普通 JSON 适配器和统一预览资源，
// 生成可直接放进 JAR 的模板，无需运行时外部文件或 Node 环境。
const fs = require('node:fs');
const path = require('node:path');
const read = name => fs.readFileSync(path.join(__dirname, name), 'utf8').replace(/\r\n/g, '\n');
const source = read('assets/preview.html');
const end = source.indexOf('<!-- 只有本段内容随结构变化');
if (end < 0) throw new Error('找不到预览模板数据段');
const html = source.slice(0, end)
  .replace('{{STYLE}}', () => read('assets/preview.css'))
  .replace('{{CODEC}}', () => read('structure-model.js'))
  .replace('{{VIEWER}}', () => read('assets/motion.js') + '\n' + read('assets/viewer.js')) +
`<!-- 由 tools/structure-renderer/sync-legacy.cjs 生成 -->
<script>
  {
    const DATA = __DATA__;
    MeowArchiveStructure.decodeStructureJson(DATA).then(({model, texture}) => {
      renderStructure(model, texture);
    }).catch(error => {
      document.getElementById('hud').textContent = '加载结构失败 · ' + error.message;
      console.error(error);
    });
  }
</script>
</body>
</html>
`;
if (html.split('__DATA__').length !== 2 || html.includes('{{')) throw new Error('模板占位符异常');
for (const version of ['1.7.10','1.8.9','1.12.2','1.13.2']) {
  const file = path.resolve(__dirname, '../..', version, 'src/main/resources/assets/meowarchive/structure-preview.html');
  const before = fs.readFileSync(file, 'utf8');
  if (before.replace(/\r\n/g, '\n') === html) continue;
  if (process.argv.includes('--check')) throw new Error(version + ' 预览模板未同步');
  fs.writeFileSync(file, before.includes('\r\n') ? html.replace(/\n/g, '\r\n') : html);
}
