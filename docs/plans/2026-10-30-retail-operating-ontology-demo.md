# 零售经营本体演示设计

**Status:** Demo design. Not implemented. Does not change the platform ontology profile.
**Date:** 2026-10-30.
**Catalog checked:** `https://lakeinsight-staging.dmetasoul.com/openmetadata/` glossary `RetailOntology`, ontology `retail-business-ontology`, schema `lakesoul.default.genie_ontology_demo`.
**Profile used:** native ontology concepts, properties and axioms as shipped in this repository. Glossary stays a SKOS vocabulary (`ADR:2026-10-17-glossaries-do-not-own-ontology-models`).

## 1. 要解决的问题

现有演示能列出术语、九个指标和七张 LakeSoul 表，形式关系只有 7 条 `SUBCLASS_OF`。度量被建成类，维度被建成类，两者之间没有发生、归属、冲减或汇总关系。目录因此回答不了经营问题，只能回答「谁是谁的一种」。

staging 上已经能核对到这些缺口：

| 现状 | 后果 |
| --- | --- |
| 本体只有 `RetailMetric`、`RetailDimension` 和 7 个子类 | 没有订单、退货、库存快照、商品、客户、门店这些真正落在表上的实体 |
| 公理只有 `SUBCLASS_OF` | 用不到互斥、基数限制、等价类、逆属性和属性链 |
| 概念绑定的 `columns` 全是空数组 | `ProductCategory` 绑整张 `dim_product`，度量列和外键列无法区分 |
| 表上的术语标签被复制到每一列 | `fact_sales.order_id` 与 `fact_sales.revenue` 带着同一组指标术语 |
| 术语与概念 IRI 相同，`conceptMappings` 为空 | 同名 IRI 没有写成平台里的映射 |
| 6 个指标没有对应概念 | `order_count`、`total_units_sold`、`average_order_value`、`return_amount`、`return_reason`、`total_units_received`、`low_stock_snapshot_count` 只存在于术语和 Metric |
| `customer_return_rate` 的本体绑定含两张事实表，术语只打在 `fact_returns` | 词表范围和本体范围不一致 |
| 目录中的 `fact_sales` 没有 `line_no`，描述仍写「一行一个订单行」 | 订单行粒度和已入库结构不一致 |
| `fact_returns` 没有 `store_key` | 退货按渠道拆，在表上没有直接外键 |
| `low_stock_snapshot_count` 把 `< 50` 写进 SQL | 阈值是指标口径，当前模型无法说明它为什么不是类公理 |

本设计把同一套星型集市重写成经营闭环：事件发生在维度上，退货冲减订单，渠道和品类通过属性到达，指标聚合数据属性。物理表仍是现在的 7 张表。

## 2. 设计原则

1. 类表示业务里可计数的东西：事件和维度。指标保留为 Metric 实体，聚合某个数据属性，不再为每个指标建一个只有 `is-a` 的 OWL 类。
2. 能在列上指认的关系写成对象属性或数据属性，并做列级绑定。整表绑定只用于类与表的对应。
3. 表上不存在的路径用属性链说明，并标明它是推导路径。`returnChannel` 是这条规则的例子。
4. 数值比较、比率和去重计数留在 Metric 的 SQL 里。当前公理表达式支持 `SOME`、`ONLY`、`VALUE`、`MIN`、`MAX`、`EXACT`，不支持 `stockOnHand < 50` 这种数据区间。
5. 术语库继续当业务词表。正式公理只写在本体 `retail-business-ontology` 上。术语通过 `conceptMappings` 指向类或属性。
6. 一行 LakeSoul 记录不是一个本体个体。不做订单行级别的 `CLASS_ASSERTION`。绑定连接类、属性和目录资产。

IRI 前缀沿用已有命名空间：

```text
https://lakesoul.demo/ontology/retail#
```

下文用前缀 `retail:`。

## 3. 场景

一门店零售闭环，粒度与现有集市一致：

- 一个销售订单由若干订单行组成。订单行发生在一个日历日、一个门店、一个客户、一个商品上，并记下数量、单价和收入。
- 一笔退货指向一个原订单，发生在自己的日历日上，记下退货数量、退货金额和原因。退货表不存门店；渠道从原订单的门店推出。
- 库存是商品 × 门店 × 快照日上的在手量和补货量。
- 商品有品类名称，客户有分群名称，门店有渠道名称。这三者是分类角色，各自没有独立维表。
- 可加指标沿事件汇总。客单价、退货率、平均库存不可沿所有维度直接相加。

```mermaid
flowchart LR
  subgraph events [事件]
    Order[SalesOrder]
    Line[SalesOrderLine]
    Ret[CustomerReturn]
    Snap[InventorySnapshot]
  end
  subgraph dims [维度与分类]
    Day[CalendarDay]
    Store[Store]
    Channel[SalesChannel]
    Cust[Customer]
    Seg[CustomerSegment]
    Prod[Product]
    Cat[ProductCategory]
  end
  Line -->|lineOf| Order
  Line -->|occurredOn| Day
  Line -->|soldAt| Store
  Line -->|placedBy| Cust
  Line -->|involvesProduct| Prod
  Ret -->|returnsOrder| Order
  Ret -->|occurredOn| Day
  Ret -->|involvesProduct| Prod
  Ret -->|placedBy| Cust
  Snap -->|occurredOn| Day
  Snap -->|heldAt| Store
  Snap -->|involvesProduct| Prod
  Store -->|hasChannel| Channel
  Cust -->|inSegment| Seg
  Prod -->|inCategory| Cat
  Ret -.->|returnChannel 属性链| Channel
```

## 4. 类

顶层两个互斥类把「发生的事情」和「用来切片的东西」分开。

| 类 | 父类 | 含义 | 绑定的表 |
| --- | --- | --- | --- |
| `BusinessEvent` | — | 经营事件 | 不直接绑表 |
| `Dimension` | — | 可复用的描述对象 | 不直接绑表 |
| `SalesOrder` | `BusinessEvent` | 由 `order_id` 标识的订单 | 当前目录的 `fact_sales`（见第 9 节分期） |
| `SalesOrderLine` | `BusinessEvent` | 订单中的一行 | 目标结构：带 `line_no` 的 `fact_sales` |
| `CustomerReturn` | `BusinessEvent` | 一笔退货 | `fact_returns` |
| `InventorySnapshot` | `BusinessEvent` | 商品 × 门店 × 快照日 | `fact_inventory` |
| `CalendarDay` | `Dimension` | 自然日 | `dim_date` |
| `Product` | `Dimension` | 商品 | `dim_product` |
| `Customer` | `Dimension` | 客户 | `dim_customer` |
| `Store` | `Dimension` | 门店 | `dim_store` |
| `ProductCategory` | `Dimension` | 品类角色 | 无独立表，由 `dim_product.category` 承载名称 |
| `CustomerSegment` | `Dimension` | 客户分群角色 | 无独立表，由 `dim_customer.segment` 承载名称 |
| `SalesChannel` | `Dimension` | 销售渠道角色 | 无独立表，由 `dim_store.channel` 承载名称 |

`RetailMetric`、`RetailDimension` 以及把 `TotalRevenue` 建成类的做法退休。已有指标改挂到第 7 节的数据属性和 Metric。

`ProductCategory`、`CustomerSegment`、`SalesChannel` 保留为类，是为了让对象属性有 range。演示数据里它们的取值是字符串，不建分类个体，也不做 `ONE_OF` 枚举，直到对列做过值域剖析。

## 5. 对象属性

特性只用平台已有枚举：`FUNCTIONAL`、`INVERSE_FUNCTIONAL`、`TRANSITIVE`、`SYMMETRIC`、`ASYMMETRIC`、`REFLEXIVE`、`IRREFLEXIVE`。本演示实际用到 `FUNCTIONAL` 和属性链。

| 属性 | domain | range | 特性 | 逆属性 | 列 |
| --- | --- | --- | --- | --- | --- |
| `occurredOn` | `BusinessEvent` | `CalendarDay` | `FUNCTIONAL` | `hasEvent` | 事实表日期键 → `dim_date.date_key` |
| `involvesProduct` | `BusinessEvent` | `Product` | `FUNCTIONAL` | `appearsIn` | `product_key` |
| `placedBy` | `SalesOrderLine`, `CustomerReturn` | `Customer` | `FUNCTIONAL` | `places` | `customer_key` |
| `soldAt` | `SalesOrderLine` | `Store` | `FUNCTIONAL` | `hostsSale` | `fact_sales.store_key` |
| `orderSoldAt` | `SalesOrder` | `Store` | `FUNCTIONAL` | `hostsOrder` | 同一 `store_key`，约定一单一店 |
| `heldAt` | `InventorySnapshot` | `Store` | `FUNCTIONAL` | `holdsStock` | `fact_inventory.store_key` |
| `lineOf` | `SalesOrderLine` | `SalesOrder` | `FUNCTIONAL` | `hasLine` | `order_id`；`hasLine` 不是函数属性 |
| `returnsOrder` | `CustomerReturn` | `SalesOrder` | `FUNCTIONAL` | `hasReturn` | `fact_returns.order_id` |
| `inCategory` | `Product` | `ProductCategory` | `FUNCTIONAL` | `categorizes` | 语义角色；名称列见数据属性 |
| `inSegment` | `Customer` | `CustomerSegment` | `FUNCTIONAL` | `segments` | 同上 |
| `hasChannel` | `Store` | `SalesChannel` | `FUNCTIONAL` | `usedByStore` | 同上 |
| `returnChannel` | `CustomerReturn` | `SalesChannel` | — | — | 无列。属性链 |

`returnChannel` 的 `propertyChain` 按顺序为：

```text
returnsOrder ∘ orderSoldAt ∘ hasChannel
```

读法：退货指向订单，订单发生在门店，门店属于渠道，因此退货具有该渠道。这解释了 `fact_returns` 没有 `store_key` 时仍然可以按渠道分析退货。查询时要能从 `fact_returns.order_id` 连到该订单的 `fact_sales.store_key`，再连 `dim_store.channel`。链成立的前提是演示约定：**一个 `order_id` 只对应一个 `store_key`**。若一单多店，`orderSoldAt` 不再是函数属性，链只能落到订单行，不能落到订单。

`hasLine`、`hasReturn`、`hasEvent`、`appearsIn` 的逆属性基数是一到多，不标 `FUNCTIONAL`。

本演示不使用 `TRANSITIVE`。品类树和日历的年—季—月若要传递，需要独立的分类实体；当前维表只把 `year`、`quarter`、`month` 放在 `dim_date` 的列上。

## 6. 数据属性

| 属性 | domain | datatype | 单位 | 标识 | 列 |
| --- | --- | --- | --- | --- | --- |
| `orderId` | `SalesOrder` | `xsd:long` | — | 是 | `fact_sales.order_id`，`fact_returns.order_id` |
| `lineNumber` | `SalesOrderLine` | `xsd:int` | — | 是 | 目标列 `fact_sales.line_no`，当前目录缺失 |
| `revenueAmount` | `SalesOrderLine` | `xsd:decimal` | `CNY` | 否 | `fact_sales.revenue` |
| `quantitySold` | `SalesOrderLine` | `xsd:int` | `unit` | 否 | `fact_sales.quantity` |
| `unitPrice` | `SalesOrderLine` | `xsd:decimal` | `CNY` | 否 | `fact_sales.unit_price` |
| `returnAmount` | `CustomerReturn` | `xsd:decimal` | `CNY` | 否 | `fact_returns.return_amount` |
| `returnedQuantity` | `CustomerReturn` | `xsd:int` | `unit` | 否 | `fact_returns.quantity` |
| `returnReason` | `CustomerReturn` | `xsd:string` | — | 否 | `fact_returns.return_reason` |
| `stockOnHand` | `InventorySnapshot` | `xsd:int` | `unit` | 否 | `fact_inventory.stock_on_hand` |
| `stockReceived` | `InventorySnapshot` | `xsd:int` | `unit` | 否 | `fact_inventory.stock_received` |
| `categoryName` | `Product` | `xsd:string` | — | 否 | `dim_product.category` |
| `segmentName` | `Customer` | `xsd:string` | — | 否 | `dim_customer.segment` |
| `channelName` | `Store` | `xsd:string` | — | 否 | `dim_store.channel` |
| `dateKey` | `CalendarDay` | `xsd:int` | — | 是 | `dim_date.date_key` |
| `snapshotDateKey` | `InventorySnapshot` | `xsd:int` | — | 否 | `fact_inventory.snapshot_date_key`，取值空间与 `dateKey` 相同 |

`isIdentifier` 只声明标识意图，不表示 LakeSoul 主键已被本体强制，也不表示跨表唯一。`returnAmount` 与 `revenueAmount` 的 domain 不同，不需要再声明属性互斥。

三个标注属性放在度量上，供人和后续发布图阅读：

| 标注属性 | 取值 |
| --- | --- |
| `grain` | 聚合前的事件粒度说明 |
| `additivity` | `additive`、`semi-additive`、`non-additive` |
| `aggregate` | `sum`、`count-distinct`、`avg`、`ratio` |

`additivity` 用 `enumValues` 限制为上述三个字符串。它不参与 OWL 推理。

## 7. 公理

公理类型只用 `SUBCLASS_OF`、`DISJOINT_WITH`、`EQUIVALENT_CLASS`。限制写在 `SUBCLASS_OF` 的表达式里。

### 7.1 子类

第 4 节表格中的每一行父类写成一条 `SUBCLASS_OF`，filler 为 `NAMED_CLASS`。

另外用基数限制写「一笔事件落在一个维度成员上」：

| 子类公理的主体 | 限制 |
| --- | --- |
| `SalesOrderLine` | `occurredOn` EXACT 1 `CalendarDay` |
| `SalesOrderLine` | `involvesProduct` EXACT 1 `Product` |
| `SalesOrderLine` | `placedBy` EXACT 1 `Customer` |
| `SalesOrderLine` | `soldAt` EXACT 1 `Store` |
| `SalesOrderLine` | `lineOf` EXACT 1 `SalesOrder` |
| `CustomerReturn` | `occurredOn` EXACT 1 `CalendarDay` |
| `CustomerReturn` | `returnsOrder` EXACT 1 `SalesOrder` |
| `CustomerReturn` | `involvesProduct` EXACT 1 `Product` |
| `InventorySnapshot` | `occurredOn` EXACT 1 `CalendarDay` |
| `InventorySnapshot` | `involvesProduct` EXACT 1 `Product` |
| `InventorySnapshot` | `heldAt` EXACT 1 `Store` |
| `Product` | `inCategory` MAX 1 `ProductCategory` |
| `Customer` | `inSegment` MAX 1 `CustomerSegment` |
| `Store` | `hasChannel` EXACT 1 `SalesChannel` |

`MAX 1` 用在品类和分群上：源列可能为空。门店渠道用 `EXACT 1`：演示里每家门店都有渠道。

### 7.2 互斥

| 公理 | 作用 |
| --- | --- |
| `BusinessEvent` DISJOINT `Dimension` | 事件和维度不是同一类东西 |
| `SalesOrderLine` DISJOINT `CustomerReturn` | 销售行不是退货 |
| `SalesOrderLine` DISJOINT `InventorySnapshot` | 销售行不是库存快照 |
| `CustomerReturn` DISJOINT `InventorySnapshot` | 退货不是库存快照 |
| `SalesOrder` DISJOINT `CustomerReturn` | 订单不是退货单 |
| `Product` DISJOINT `Customer` DISJOINT `Store` DISJOINT `CalendarDay` | 四个维表不是同一类对象。平台的 `DISJOINT_WITH` 是成对公理，这里写成 6 条成对公理 |

### 7.3 等价类

`ChannelAttributedReturn` 定义为：

```text
EQUIVALENT_CLASS
  ChannelAttributedReturn
  ≡ CustomerReturn ⊓ returnChannel SOME SalesChannel
```

表达式种类是 `INTERSECTION`，第二个操作数是 `RESTRICTION` / `SOME`。这个类没有自己的表。它表示「可以沿属性链落到渠道的退货」。推理器或后续的解释查询可以用它说明：退货按渠道分析依赖 `returnsOrder`、`orderSoldAt`、`hasChannel`，而不是 `fact_returns` 上的一列。

不把 `stockOnHand < 50` 写成等价类。低库存阈值留在指标 `low_stock_snapshot_count` 的 SQL 中，并在描述里写明阈值 `50` 是演示口径。

## 8. 指标

指标仍是 OpenMetadata Metric。本体侧用标注属性说明可加性，并用概念绑定把 Metric 指到数据属性所在的事件类。

| Metric | 聚合 | 可加性 | 口径 |
| --- | --- | --- | --- |
| `total_revenue` | `SUM(revenueAmount)` | additive | 订单行毛收入，不扣退货 |
| `total_units_sold` | `SUM(quantitySold)` | additive | 销售数量 |
| `order_count` | `COUNT(DISTINCT orderId)` | non-additive | 跨订单行去重。沿商品、门店拆开后不能把各片的订单数相加 |
| `average_order_value` | `SUM(revenueAmount) / COUNT(DISTINCT orderId)` | non-additive | 客单价。先分别汇总再相除 |
| `return_amount` | `SUM(returnAmount)` | additive | 退货金额，按退货事件汇总 |
| `total_units_received` | `SUM(stockReceived)` | additive | 快照上的补货量 |
| `avg_stock_on_hand` | `AVG(stockOnHand)` | semi-additive | 对快照格平均。沿时间平均没有库存含义；库存应取时点 |
| `low_stock_snapshot_count` | 快照格 `stockOnHand < 50` 的计数 | semi-additive | 计数的是快照格，不是 SKU 数，也不是门店数 |
| `customer_return_rate` | 见下 | non-additive | 比率 |

`customer_return_rate` 在现有 SQL 里是两张表各自求和后相除，没有日期对齐。演示改成写明的日口径：

```text
按日历日 d：
  分子 = 退货日 = d 的 returnAmount 之和
  分母 = 销售日 = d 的 revenueAmount 之和
  分母为 0 时该日无比率
```

这是「同一天的退货额相对同一天的销售额」，不是「某订单的退货比例」。订单级比率另设 `order_matched_return_rate`：只统计能经 `returnsOrder` 连到销售订单的退货额，除以这些订单的 `revenueAmount`。两个比率都保留，避免把现在这条跨表 SQL 说成订单级退货率。

`avg_stock_on_hand` 的描述与类粒度对齐：平均值的一行是「快照日 × 商品 × 门店」。目录里 `fact_inventory` 的描述写「每月 1 号」。类定义仍是快照日；若剖析结果只有每月 1 号，把周期写进指标描述，不把类改成 `CalendarMonth`。

## 9. 与当前目录的分期

目标模型按 Flink 脚本里的订单行主键 `(order_id, line_no)` 设计。staging 已入库的 `fact_sales` 没有 `line_no`。绑定分两期，避免把缺失列写成已经落地。

**第一期，按当前目录绑定**

- `fact_sales` 绑 `SalesOrder`，不绑 `SalesOrderLine`。
- `orderSoldAt`、`placedBy`、`involvesProduct`、`occurredOn`、`revenueAmount`、`quantitySold`、`unitPrice` 的 domain 在这一期临时放到 `SalesOrder`。
- 不创建 `lineNumber` 的列绑定。
- `SalesOrderLine` 和 `lineOf` 可以先作为类和属性存在，描述中标明「等待 `line_no`」。
- 订单级客单价和 `order_count` 在没有行号时与行数可能重合。指标描述写明这一期不能区分订单和订单行。

**第二期，脚本与目录对齐之后**

- `fact_sales` 补上 `line_no` 并重新摄入。
- 类绑定改为 `SalesOrderLine`。
- `lineNumber` 绑定 `line_no`。
- `revenueAmount`、`quantitySold`、`unitPrice`、`soldAt`、`placedBy`、`involvesProduct`、`occurredOn` 的 domain 改回 `SalesOrderLine`。
- `SalesOrder` 只保留 `orderId` 和 `orderSoldAt`。`orderSoldAt` 仍要求一单一个 `store_key`。

两期都立即可以做的绑定：

| 类或属性 | 资产 |
| --- | --- |
| `CustomerReturn` | `fact_returns` |
| `InventorySnapshot` | `fact_inventory` |
| `CalendarDay` | `dim_date` |
| `Product` | `dim_product` |
| `Customer` | `dim_customer` |
| `Store` | `dim_store` |
| `occurredOn` | `fact_returns.date_key`，`fact_inventory.snapshot_date_key`，以及第一期的 `fact_sales.date_key` |
| `returnAmount` | `fact_returns.return_amount` |
| `returnReason` | `fact_returns.return_reason` |
| `stockOnHand` | `fact_inventory.stock_on_hand` |
| `stockReceived` | `fact_inventory.stock_received` |
| `categoryName` | `dim_product.category` |
| `segmentName` | `dim_customer.segment` |
| `channelName` | `dim_store.channel` |
| `dateKey` | `dim_date.date_key` |

概念绑定使用已有的 binding API，把列写进 `columns`。类绑定表，属性绑定列。`ChannelAttributedReturn` 和 `returnChannel` 不绑列。

## 10. 术语库怎么改

术语库 `RetailOntology` 继续保留三个主题：`SalesPerformance`、`CustomerReturns`、`InventoryHealth`。主题是 SKOS 层级，不导入为 OWL 类。

| 术语 | 映射到 |
| --- | --- |
| `TotalRevenue` | Metric `total_revenue`，数据属性 `revenueAmount` |
| `TotalUnitsSold` | Metric `total_units_sold`，数据属性 `quantitySold` |
| `OrderCount` | Metric `order_count`，数据属性 `orderId` |
| `AverageOrderValue` | Metric `average_order_value` |
| `ReturnAmount` | Metric `return_amount`，数据属性 `returnAmount` |
| `CustomerReturnRate` | Metric `customer_return_rate` |
| `ReturnReason` | 数据属性 `returnReason` |
| `AverageStockOnHand` | Metric `avg_stock_on_hand`，数据属性 `stockOnHand` |
| `TotalUnitsReceived` | Metric `total_units_received`，数据属性 `stockReceived` |
| `LowStockSnapshotCount` | Metric `low_stock_snapshot_count` |
| `ProductCategory` | 类 `ProductCategory`，数据属性 `categoryName` |
| `CustomerSegment` | 类 `CustomerSegment`，数据属性 `segmentName` |
| `SalesChannel` | 类 `SalesChannel`，数据属性 `channelName` |
| `CalendarDate` | 类 `CalendarDay` |

映射写入术语和概念两侧的 `conceptMappings`。只共享 IRI 字符串不算映射完成。

列上的术语标签收束到真正的角色列，去掉「整表复制到每一列」：

| 保留标签的列 | 术语 |
| --- | --- |
| `fact_sales.revenue` | `TotalRevenue` |
| `fact_sales.quantity` | `TotalUnitsSold` |
| `fact_sales.order_id` | `OrderCount` |
| `fact_returns.return_amount` | `ReturnAmount`、`CustomerReturnRate` |
| `fact_returns.return_reason` | `ReturnReason` |
| `fact_sales.revenue` | `CustomerReturnRate` 同时保留，与本体的双表绑定一致 |
| `fact_inventory.stock_on_hand` | `AverageStockOnHand`、`LowStockSnapshotCount` |
| `fact_inventory.stock_received` | `TotalUnitsReceived` |
| `dim_product.category` | `ProductCategory` |
| `dim_customer.segment` | `CustomerSegment` |
| `dim_store.channel` | `SalesChannel` |
| `dim_date.date_key`，三张事实表的日期键 | `CalendarDate` |

外键列 `product_key`、`customer_key`、`store_key` 不再打指标术语。它们的含义由对象属性绑定表达。

根术语显示名「零售分析本体」与术语库显示名「零售业务本体」对齐。主题描述里的 Genie `mv_sales_performance` 和本体描述里的 Northwind 字样删掉，改成本文的事件—维度口径。

## 11. 这套模型能回答什么

当前的 subclass 模型回答不了下面这些句子。新模型里的依据写在右边。

| 问题 | 依据 |
| --- | --- |
| 退货金额为什么能按渠道看，表上却没有门店？ | `returnChannel` 属性链，加上一单一个门店的约定 |
| 为什么不能把各商品的订单数加总成总订单数？ | `order_count` 的 `additivity = non-additive`，聚合是 `count-distinct` |
| 客单价为什么不能对店均后再平均？ | `average_order_value` 是比率，必须先汇总再相除 |
| 平均库存为什么不能把每天的平均值再平均成月库存？ | `avg_stock_on_hand` 是快照格上的 `semi-additive`，时间方向应取时点 |
| 退货率的分子和分母各按哪一天？ | 日口径按各自事件的 `occurredOn`；订单口径才用 `returnsOrder` |
| 低库存阈值为什么不在类公理里？ | 平台表达式没有数值区间限制；阈值留在指标 SQL |
| 品类为什么不是整张商品表？ | 类是 `Product`，品类是 `categoryName` / `inCategory` |
| 销售行、退货、库存快照为什么不能当成一种事实？ | 三条成对 `DISJOINT_WITH` |

## 12. 明确不做

- 不把每一行订单、客户、商品建成 `CLASS_ASSERTION` 个体。
- 不把 `< 50`、除法和去重表达成 OWL 限制。
- 不在术语库上补类、属性和公理。
- 不为年、季、月、品类树增加没有维表支撑的传递属性。
- 不改 LakeSoul 分区、主键和 hash 设计。`line_no` 是否补列是数据侧的第二期，本设计只规定绑定如何跟着变。
- 不新增平台公理类型。若以后要表达数值区间，再单独做表达式扩展。

## 13. 验收

演示落地后，用本体 API 就能核对，而不只看页面：

1. `retail-business-ontology` 的类不少于第 4 节的 13 个，且不再把 `TotalRevenue` 作为类。
2. 公理同时存在 `SUBCLASS_OF`、`DISJOINT_WITH`、`EQUIVALENT_CLASS`，并且至少一条 `SUBCLASS_OF` 的表达式是 `EXACT` 限制。
3. `returnChannel.propertyChain` 的顺序是 `returnsOrder`、`orderSoldAt`、`hasChannel`。
4. `revenueAmount` 的列绑定只有 `fact_sales.revenue`；`categoryName` 只有 `dim_product.category`。
5. 术语 `TotalRevenue` 的 `conceptMappings` 指向对应概念或属性，不只是 IRI 字符串相同。
6. `fact_sales.order_id` 不再携带 `TotalRevenue` 术语标签。
7. `customer_return_rate` 的描述写明日口径；`order_matched_return_rate` 单独存在并引用 `returnsOrder`。
