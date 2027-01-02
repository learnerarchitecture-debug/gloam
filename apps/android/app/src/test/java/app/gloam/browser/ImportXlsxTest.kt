package app.gloam.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ImportXlsxTest {

    private fun buildXlsx(sheetXml: String, sharedXml: String? = null): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("xl/workbook.xml"))
            zip.write("<workbook><sheets><sheet name=\"Passwords\" sheetId=\"1\"/></sheets></workbook>".toByteArray())
            zip.closeEntry()
            if (sharedXml != null) {
                zip.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
                zip.write(sharedXml.toByteArray())
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            zip.write(sheetXml.toByteArray())
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    @Test
    fun parsesChromeStylePasswordSheetWithSharedStrings() {
        val shared = """
            <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <si><t>name</t></si><si><t>url</t></si><si><t>username</t></si><si><t>password</t></si>
              <si><t>Example</t></si><si><t>https://example.com/login</t></si><si><t>alice</t></si>
              <si><t>s3cret!</t></si><si><t>Bank</t></si><si><t>https://bank.example/</t></si>
              <si><t>bob</t></si><si><t>hunter2</t></si>
            </sst>
        """.trimIndent()
        val sheet = """
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>
              <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c><c r="C1" t="s"><v>2</v></c><c r="D1" t="s"><v>3</v></c></row>
              <row r="2"><c r="A2" t="s"><v>4</v></c><c r="B2" t="s"><v>5</v></c><c r="C2" t="s"><v>6</v></c><c r="D2" t="s"><v>7</v></c></row>
              <row r="3"><c r="A3" t="s"><v>8</v></c><c r="B3" t="s"><v>9</v></c><c r="C3" t="s"><v>10</v></c><c r="D3" t="s"><v>11</v></c></row>
            </sheetData></worksheet>
        """.trimIndent()
        val parsed = ImportManager.parseXlsx(buildXlsx(sheet, shared))
        assertEquals(2, parsed.logins.size)
        assertEquals("alice", parsed.logins[0].username)
        assertEquals("s3cret!", parsed.logins[0].password)
        assertEquals("https://example.com/login", parsed.logins[0].url)
        assertEquals("Example", parsed.logins[0].title)
        assertEquals("bob", parsed.logins[1].username)
        assertEquals("https://bank.example/", parsed.logins[1].url)
    }

    @Test
    fun parsesInlineStringsAndSparseColumns() {
        val sheet = """
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>
              <row r="1"><c r="A1" t="inlineStr"><is><t>url</t></is></c><c r="C1" t="inlineStr"><is><t>username</t></is></c><c r="D1" t="inlineStr"><is><t>password</t></is></c></row>
              <row r="2"><c r="A2" t="inlineStr"><is><t>https://site.example/</t></is></c><c r="C2" t="inlineStr"><is><t>dana</t></is></c><c r="D2" t="inlineStr"><is><t>pw123</t></is></c></row>
            </sheetData></worksheet>
        """.trimIndent()
        val parsed = ImportManager.parseXlsx(buildXlsx(sheet))
        assertEquals(1, parsed.logins.size)
        assertEquals("dana", parsed.logins[0].username)
        assertEquals("pw123", parsed.logins[0].password)
    }

    @Test
    fun rejectsNonZipGarbage() {
        val parsed = ImportManager.parseXlsx(ByteArray(8) { 1 })
        assertTrue(parsed.total == 0)
    }
}
