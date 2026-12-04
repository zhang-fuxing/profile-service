package com.zhangfuxing.profileservice.filetransfer.dto;

import org.springframework.data.domain.Page;

import java.util.List;
import java.util.function.Function;

/**
 * 分页结果。
 *
 * <p>只暴露前端真正需要的分页元数据，不把 Spring Data 的 {@code Page} 结构直接丢出去——
 * 那会把 {@code pageable}、{@code sort} 之类的内部对象一起序列化，既啰嗦又把实现细节固化。</p>
 *
 * @param content    当前页数据
 * @param page       页码，从 0 开始
 * @param size       每页条数
 * @param total      总条数
 * @param totalPages 总页数
 * @param hasNext    是否还有下一页
 * @param <T>        行类型
 */
public record PageView<T>(List<T> content, int page, int size, long total, int totalPages, boolean hasNext) {

    /**
     * 把 Spring Data 的一页映射成对外视图。
     *
     * @param source 原始分页结果
     * @param mapper 行转换函数
     * @param <S>    原始行类型
     * @param <T>    对外行类型
     * @return 分页视图
     */
    public static <S, T> PageView<T> of(Page<S> source, Function<S, T> mapper) {
        return new PageView<>(source.getContent().stream().map(mapper).toList(),
                source.getNumber(), source.getSize(), source.getTotalElements(),
                source.getTotalPages(), source.hasNext());
    }
}
