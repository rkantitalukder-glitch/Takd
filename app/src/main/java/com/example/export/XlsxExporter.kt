package com.example.export

import com.example.model.SavedAccountRecord
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object XlsxExporter {

    private fun escapeXml(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            val code = ch.code
            if (code in 0x00..0x08 || code == 0x0B || code == 0x0C || code in 0x0E..0x1F) {
                continue
            }
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun writeXlsx(accounts: List<SavedAccountRecord>, outputStream: OutputStream) {
        val bytes = buildAccountsXlsxBytes(accounts)
        outputStream.write(bytes)
        outputStream.flush()
    }

    fun buildAccountsXlsxBytes(accounts: List<SavedAccountRecord>): ByteArray {
        val rows = buildList {
            add(listOf("Number", "Password", "Name", "2FA Key"))
            for (acc in accounts) {
                add(listOf(acc.phone, acc.password, acc.username, acc.twoFactorKey))
            }
        }

        val stringIndexMap = LinkedHashMap<String, Int>()
        val sharedStrings = ArrayList<String>()
        var totalStringCount = 0

        fun intern(value: String): Int {
            totalStringCount++
            return stringIndexMap.getOrPut(value) {
                val idx = sharedStrings.size
                sharedStrings.add(value)
                idx
            }
        }

        val colLetters = listOf("A", "B", "C", "D")
        val sheetRowsXml = buildString {
            rows.forEachIndexed { rIdx, row ->
                val styleIdx = if (rIdx == 0) 2 else 1
                append("<row r=\"${rIdx + 1}\">")
                row.forEachIndexed { cIdx, cellVal ->
                    val sIdx = intern(cellVal)
                    val ref = "${colLetters[cIdx]}${rIdx + 1}"
                    append("<c r=\"$ref\" t=\"s\" s=\"$styleIdx\"><v>$sIdx</v></c>")
                }
                append("</row>")
            }
        }

        val sharedStringsXml = buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            append("""<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="$totalStringCount" uniqueCount="${sharedStrings.size}">""")
            for (s in sharedStrings) {
                append("""<si><t xml:space="preserve">${escapeXml(s)}</t></si>""")
            }
            append("</sst>")
        }

        val sheet1Xml = buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
            append("""<dimension ref="A1:D${rows.size}"/>""")
            append("""<sheetViews><sheetView workbookViewId="0"/></sheetViews>""")
            append("""<sheetFormatPr defaultRowHeight="15"/>""")
            append("""<cols>""")
            append("""<col min="1" max="1" width="22" customWidth="1"/>""")
            append("""<col min="2" max="2" width="22" customWidth="1"/>""")
            append("""<col min="3" max="3" width="26" customWidth="1"/>""")
            append("""<col min="4" max="4" width="38" customWidth="1"/>""")
            append("""</cols>""")
            append("""<sheetData>$sheetRowsXml</sheetData>""")
            append("""</worksheet>""")
        }

        val stylesXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""" +
            """<fonts count="2">""" +
            """<font><sz val="11"/><name val="Calibri"/></font>""" +
            """<font><b/><sz val="11"/><name val="Calibri"/></font>""" +
            """</fonts>""" +
            """<fills count="2">""" +
            """<fill><patternFill patternType="none"/></fill>""" +
            """<fill><patternFill patternType="gray125"/></fill>""" +
            """</fills>""" +
            """<borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>""" +
            """<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>""" +
            """<cellXfs count="3">""" +
            """<xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>""" +
            """<xf numFmtId="49" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>""" +
            """<xf numFmtId="49" fontId="1" fillId="0" borderId="0" xfId="0" applyNumberFormat="1" applyFont="1"/>""" +
            """</cellXfs>""" +
            """<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>""" +
            """</styleSheet>"""

        val workbookXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">""" +
            """<sheets><sheet name="Accounts" sheetId="1" r:id="rId1"/></sheets>""" +
            """</workbook>"""

        val workbookRelsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
            """<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>""" +
            """<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""" +
            """<Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>""" +
            """</Relationships>"""

        val rootRelsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
            """<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>""" +
            """</Relationships>"""

        val contentTypesXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""" +
            """<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""" +
            """<Default Extension="xml" ContentType="application/xml"/>""" +
            """<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>""" +
            """<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""" +
            """<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""" +
            """<Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/>""" +
            """</Types>"""

        val entries = listOf(
            "[Content_Types].xml" to contentTypesXml,
            "_rels/.rels" to rootRelsXml,
            "xl/workbook.xml" to workbookXml,
            "xl/_rels/workbook.xml.rels" to workbookRelsXml,
            "xl/styles.xml" to stylesXml,
            "xl/sharedStrings.xml" to sharedStringsXml,
            "xl/worksheets/sheet1.xml" to sheet1Xml
        )

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
