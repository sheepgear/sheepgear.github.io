#!/usr/bin/env node
/**
 * encrypt-apk-asset.js — 将 SHEEPGEAR-单文件.html（或 index.html）使用 SHA-256 CTR 256-bit 流密码
 * 加密为二进制容器 sg.dat（"SGV1" + 16B 随机 IV + 密文），供安卓原生 MainActivity 在内存中流式解密加载。
 *
 * 效果：
 *  1. 把 SHEEPGEAR.apk 改后缀 .zip 解压后，assets/ 下不存在明文 index.html，只有高熵乱码 sg.dat；
 *  2. 密钥与安卓应用包名 (io.github.sheepgear) 强绑定，二次改包名重打包即导致密钥失效无法解密。
 *
 * 用法：
 *   node tools/encrypt-apk-asset.js <输入HTML路径> <输出sg.dat路径> [--verify]
 */
'use strict'

const fs = require('fs')
const path = require('path')
const crypto = require('crypto')

const MAGIC = Buffer.from('SGV1', 'ascii') // 4 bytes
const PKG_ID = 'io.github.sheepgear'
const SALT = '2026-A9F4-7C2E-D18B'

function deriveMasterKey(pkgName) {
  return crypto.createHash('sha256')
    .update('SG-NATIVE-VAULT::' + pkgName + '::' + SALT, 'utf8')
    .digest() // 32 bytes
}

function cryptCtrSha256(inputBuf, masterKey, iv) {
  const out = Buffer.allocUnsafe(inputBuf.length)
  const blockIn = Buffer.allocUnsafe(32 + 16 + 4)
  masterKey.copy(blockIn, 0)
  iv.copy(blockIn, 32)
  let offset = 0
  let counter = 0
  while (offset < inputBuf.length) {
    blockIn.writeUInt32BE(counter >>> 0, 48)
    const ks = crypto.createHash('sha256').update(blockIn).digest()
    const chunk = Math.min(32, inputBuf.length - offset)
    for (let i = 0; i < chunk; i++) {
      out[offset + i] = inputBuf[offset + i] ^ ks[i]
    }
    offset += chunk
    counter++
  }
  return out
}

function encryptHtmlToDat(inFile, outFile) {
  const plain = fs.readFileSync(inFile)
  // 用内容确定性派生 16B IV（或随机 IV）：用内容 SHA-256 前 16B 可使相同构建产出确定性 sg.dat，便于版本比对且每次构建随 hash 变化！
  const iv = crypto.createHash('sha256').update(plain).update('SGV1-IV').digest().subarray(0, 16)
  const masterKey = deriveMasterKey(PKG_ID)
  const cipher = cryptCtrSha256(plain, masterKey, iv)
  const finalBuf = Buffer.concat([MAGIC, iv, cipher])
  fs.mkdirSync(path.dirname(outFile), { recursive: true })
  fs.writeFileSync(outFile, finalBuf)
  return { plainBytes: plain.length, datBytes: finalBuf.length, plainSha256: crypto.createHash('sha256').update(plain).digest('hex') }
}

function decryptDatToBuffer(datFile, pkgName) {
  const raw = fs.readFileSync(datFile)
  if (raw.length < 24 || raw.subarray(0, 4).toString('ascii') !== 'SGV1') {
    throw new Error('Invalid SGV1 container header')
  }
  const iv = raw.subarray(4, 20)
  const cipher = raw.subarray(20)
  const masterKey = deriveMasterKey(pkgName || PKG_ID)
  return cryptCtrSha256(cipher, masterKey, iv)
}

if (require.main === module) {
  const args = process.argv.slice(2)
  const verify = args.includes('--verify')
  const pos = args.filter(a => !a.startsWith('--'))
  if (pos.length < 2) {
    console.error('Usage: node tools/encrypt-apk-asset.js <input.html> <output/sg.dat> [--verify]')
    process.exit(1)
  }
  const inPath = path.resolve(pos[0])
  const outPath = path.resolve(pos[1])
  const res = encryptHtmlToDat(inPath, outPath)
  if (verify) {
    const dec = decryptDatToBuffer(outPath, PKG_ID)
    const decSha = crypto.createHash('sha256').update(dec).digest('hex')
    if (decSha !== res.plainSha256) {
      throw new Error('SGV1 round-trip verification FAILED!')
    }
  }
  console.log(`encrypted APK vault -> ${outPath} (${res.datBytes} bytes, verified=${verify})`)
}

module.exports = { deriveMasterKey, cryptCtrSha256, encryptHtmlToDat, decryptDatToBuffer, PKG_ID }
