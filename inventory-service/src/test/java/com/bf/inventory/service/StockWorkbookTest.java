package com.bf.inventory.service;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.util.List;
import java.util.zip.ZipInputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class StockWorkbookTest {
    @Test void writesValidXmlWithFormulaLikeStringsAndLargeDecimalsAsText() throws Exception {
        var bytes=StockWorkbook.write(List.of("name","quantity","large"),List.of(List.of("=1+1\u0000<&",new BigDecimal("1.250"),new BigDecimal("9007199254740993"))));
        String sheet=null;int entries=0;
        try(var zip=new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for(var entry=zip.getNextEntry();entry!=null;entry=zip.getNextEntry()) {
                var xml=zip.readAllBytes();entries++;
                var factory=DocumentBuilderFactory.newInstance();factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
                factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
                if(entry.getName().equals("xl/worksheets/sheet1.xml"))sheet=new String(xml,java.nio.charset.StandardCharsets.UTF_8);
            }
        }
        assertThat(entries).isEqualTo(5);
        assertThat(sheet).contains("=1+1","9007199254740993","inlineStr","1.250").doesNotContain("<f>","\u0000");
    }
}
