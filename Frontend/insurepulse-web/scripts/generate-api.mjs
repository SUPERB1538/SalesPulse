import { readFile, writeFile } from 'node:fs/promises'
import openapiTS, { astToString } from 'openapi-typescript'
import ts from 'typescript'

const check = process.argv.includes('--check')
const fromJava = !check || process.argv.includes('--from-java')
const schemaPath = 'openapi.json'
const typesPath = 'src/api.d.ts'
const source = fromJava ? '../../Backend/Java/insurepulse-api/target/openapi.json' : schemaPath
const document = JSON.parse(await readFile(source, 'utf8'))
// Springdoc includes the random integration-test port in its generated server URL.
delete document.servers
const schema = JSON.stringify(document, null, 2) + '\n'
const types = '// Generated from Java OpenAPI. Run pnpm api:generate to update.\n'
  + astToString(await openapiTS(document, {
    alphabetize: true,
    transform(schema) {
      if (schema.type === 'string' && schema.format === 'binary') {
        return ts.factory.createTypeReferenceNode('Blob')
      }
    },
  }))

for (const [path, content] of [[schemaPath, schema], [typesPath, types]]) {
  if (check) {
    if ((await readFile(path, 'utf8')).replaceAll('\r\n', '\n') !== content) {
      throw Error(path + ' differs from OpenAPI. Run Java verify, then pnpm api:generate.')
    }
  } else {
    await writeFile(path, content)
  }
}
