package com.herbmind.ingestion;

/**
 * 导入被取消（FR-855）：由 {@link ImportPipeline.Progress#cancelled()} 在安全点触发，不是错误。
 * <p>抛出时数据库中不应有该书已提交的内容——写库在事务里，取消只会在提交前被观测到。
 */
public class ImportCancelledException extends RuntimeException {

    public ImportCancelledException() {
        super("导入已取消");
    }
}
