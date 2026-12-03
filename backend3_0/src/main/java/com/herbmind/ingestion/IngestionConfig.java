package com.herbmind.ingestion;

import com.herbmind.ingestion.nature.NaturePrefill;
import com.herbmind.ingestion.vocab.VocabService;
import com.herbmind.norm.NormService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

import java.io.IOException;
import java.io.InputStream;

/**
 * 导入链的装配：判定表与词表都是随代码发布的资源（plan/00 §7.3 OPS-1），
 * 所以在这里一次性读入内存，导入过程中不再二次读盘。
 */
@Configuration
public class IngestionConfig {

    @Bean
    public VocabService vocabService(ResourceLoader loader,
                                     @Value("${herbmind.vocab-location:classpath:vocab/vocab.csv}") String location) {
        Resource resource = loader.getResource(location);
        try (InputStream in = resource.getInputStream()) {
            return VocabService.load(in);
        } catch (IOException e) {
            throw new IllegalStateException("读取词表失败：" + location, e);
        }
    }

    @Bean
    public NaturePrefill naturePrefill() {
        return NaturePrefill.loadFromClasspath("nature/prefill_rules.csv");
    }

    @Bean
    public ImportPipeline importPipeline(NaturePrefill naturePrefill, NormService normService,
                                         VocabService vocabService) {
        return new ImportPipeline(naturePrefill, normService, vocabService);
    }
}
