package com.bf.inventory.service;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import java.io.IOException;

/** Small OOXML writer: inline strings are always text, never formulas or external links. */
public final class StockWorkbook {
    private StockWorkbook() {}
    public static byte[] write(List<String> headings,List<List<Object>> rows) {
        try(var bytes=new ByteArrayOutputStream();var zip=new ZipOutputStream(bytes,StandardCharsets.UTF_8)) {
            entry(zip,"[Content_Types].xml","""
                <?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>
                """);
            entry(zip,"_rels/.rels","""
                <?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>
                """);
            entry(zip,"xl/workbook.xml","""
                <?xml version="1.0" encoding="UTF-8"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Inventory" sheetId="1" r:id="rId1"/></sheets></workbook>
                """);
            entry(zip,"xl/_rels/workbook.xml.rels","""
                <?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>
                """);
            zip.putNextEntry(new ZipEntry("xl/worksheets/sheet1.xml"));
            var xml=XMLOutputFactory.newFactory().createXMLStreamWriter(zip,"UTF-8");
            xml.writeStartDocument("UTF-8","1.0");xml.writeStartElement("worksheet");xml.writeDefaultNamespace("http://schemas.openxmlformats.org/spreadsheetml/2006/main");xml.writeStartElement("sheetData");
            row(xml,headings.stream().map(v->(Object)v).toList(),1);
            for(int i=0;i<rows.size();i++)row(xml,rows.get(i),i+2);
            xml.writeEndElement();xml.writeEndElement();xml.writeEndDocument();xml.flush();zip.closeEntry();zip.finish();
            return bytes.toByteArray();
        } catch(IOException|XMLStreamException e) { throw new IllegalStateException("Cannot generate inventory workbook",e); }
    }
    private static void row(javax.xml.stream.XMLStreamWriter xml,List<Object> values,int number) throws XMLStreamException {
        xml.writeStartElement("row");xml.writeAttribute("r",Integer.toString(number));
        for(Object value:values) {
            xml.writeStartElement("c");
            if(value instanceof BigDecimal decimal && decimal.precision()<=15) {
                xml.writeAttribute("t","n");xml.writeStartElement("v");xml.writeCharacters(decimal.toPlainString());xml.writeEndElement();
            } else {
                xml.writeAttribute("t","inlineStr");xml.writeStartElement("is");xml.writeStartElement("t");
                xml.writeAttribute("xml","http://www.w3.org/XML/1998/namespace","space","preserve");
                String text=value==null?"":value instanceof BigDecimal d?d.toPlainString():String.valueOf(value);
                StringBuilder safe=new StringBuilder();text.codePoints().forEach(c->{if(c==9||c==10||c==13||(c>=32&&c<=0xD7FF)||(c>=0xE000&&c<=0xFFFD)||(c>=0x10000&&c<=0x10FFFF))safe.appendCodePoint(c);else safe.append('\uFFFD');});
                xml.writeCharacters(safe.toString());xml.writeEndElement();xml.writeEndElement();
            }
            xml.writeEndElement();
        }
        xml.writeEndElement();
    }
    private static void entry(ZipOutputStream zip,String name,String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));zip.write(content.strip().getBytes(StandardCharsets.UTF_8));zip.closeEntry();
    }
}
