package com.herbmind.ingestion;

import com.herbmind.ingestion.nature.NaturePrefill;
import com.herbmind.ingestion.vocab.VocabSeed;
import com.herbmind.ingestion.vocab.VocabRepository;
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
 * 导入链的装配。
 * <p>判定表仍随代码发布（plan/00 §7.3 OPS-1），一次读入不二次读盘；
 * 词表则改为"文件为种子 + 在线增量"（需求说明书 §7.6）：种子在这里读出、由 {@link VocabService}
 * 幂等合并进库，运行时匹配一律走内存快照。
 */
@Configuration
public class IngestionConfig {

    @Bean
    public VocabService vocabService(VocabRepository repo, NormService normService, ResourceLoader loader,
                                     @Value("${herbmind.vocab-location:classpath:vocab/vocab.csv}") String location,
                                     @Value("${herbmind.vocab-herb-alias:classpath:vocab/herb_alias.csv}")
                                     String herbAlias,
                                     @Value("${herbmind.vocab-formula-alias:classpath:vocab/formula_alias.csv}")
                                     String formulaAlias,
                                     @Value("${herbmind.vocab-stopwords:classpath:vocab/stopwords.csv}")
                                     String stopwords) {
        VocabSeed seed = VocabSeed.load(open(loader, location), open(loader, herbAlias),
                open(loader, formulaAlias), open(loader, stopwords));
        return new VocabService(repo, seed, normService);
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

    /** 别名表与停用表可以缺省：缺文件时按空表处理，不让装配依赖"必须存在的资源"。 */
    private InputStream open(ResourceLoader loader, String location) {
        Resource resource = loader.getResource(location);
        if (!resource.exists()) {
            return null;
        }
        try {
            return resource.getInputStream();
        } catch (IOException e) {
            throw new IllegalStateException("读取资源失败：" + location, e);
        }
    }
}
