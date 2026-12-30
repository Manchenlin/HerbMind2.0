<template>
  <div class="row wrap" style="margin-bottom: 14px">
    <button class="btn sm" type="button" @click="back">← 返回任务列表</button>
    <span class="spacer" style="flex: 1"></span>
    <button class="btn sm" type="button" :disabled="loading" @click="reloadAll">
      <span v-if="loading" class="spinner"></span> 刷新
    </button>
  </div>

  <StateBlock
    :loading="loading && !task"
    :error="error"
    :trace-id="traceId"
    :empty="false"
    @retry="reloadAll"
  >
    <template v-if="task">
      <!-- 概览头 -->
      <section class="card">
        <div class="row wrap" style="gap: 10px">
          <span class="badge" :class="toneOf(task.status)">{{ task.status }}</span>
          <span v-if="task.stage" class="badge line">环节 {{ task.stage }}</span>
          <span v-if="task.errorKind" class="badge err">{{ task.errorKind }}</span>
          <span class="spacer" style="flex: 1"></span>
          <button
            v-if="isRunning"
            class="btn sm"
            type="button"
            :disabled="cancelling"
            @click="doCancel"
          >
            {{ cancelling ? '取消中…' : '取消导入' }}
          </button>
          <button
            v-if="task.status === '失败' || task.status === '已取消'"
            class="btn sm primary"
            type="button"
            :disabled="retrying"
            @click="openRetry"
          >
            {{ retrying ? '重试中…' : '重试导入' }}
          </button>
        </div>

        <!-- 执行进度（FR-852）：阶段 + 已处理/总数 + 最后心跳 -->
        <div v-if="isRunning" class="mt" style="display: flex; align-items: center; gap: 10px">
          <div style="flex: 1; height: 8px; background: #eef2f7; border-radius: 4px; overflow: hidden">
            <div
              :style="{
                width: percent + '%',
                height: '100%',
                background: '#2f6bff',
                transition: 'width .3s'
              }"
            ></div>
          </div>
          <span class="mono" style="font-size: 12px">{{ progressText }}</span>
        </div>
        <div v-if="isRunning" class="sub" style="margin-top: 6px">
          {{ task.cancelRequested ? '已请求取消，将在下一个检查点停止' : '每 2 秒自动刷新' }}
        </div>

        <dl class="kv mt">
          <dt>任务标识</dt>
          <dd class="mono">{{ task.taskId }}</dd>
          <dt>书目</dt>
          <dd class="mono">{{ task.bookId }}</dd>
          <dt>创建 / 开始 / 结束</dt>
          <dd>
            {{ fmtTime(task.createdAt) }} · {{ fmtTime(task.startedAt) }} ·
            {{ fmtTime(task.finishedAt) }}
          </dd>
        </dl>
      </section>

      <div class="tabs" style="margin-top: 16px">
        <button
          v-for="t in TABS"
          :key="t.key"
          type="button"
          :class="{ on: tab === t.key }"
          @click="switchTab(t.key)"
        >
          {{ t.label }}
          <span v-if="t.key === 'review' && reviewTotal" class="badge line" style="margin-left: 6px">
            {{ reviewTotal }}
          </span>
        </button>
      </div>

      <!-- 概览 -->
      <template v-if="tab === 'overview'">
        <div class="grid c4">
          <div class="stat">
            <div class="k">解析单元</div>
            <div class="v">{{ task.totalUnits }}</div>
            <div class="f">切分后条数</div>
          </div>
          <div class="stat">
            <div class="k">去重 / 碎片</div>
            <div class="v">{{ task.dedupCount }}<small>&nbsp;/ {{ task.fragmentCount }}</small></div>
            <div class="f">重复条数 / 过短碎片</div>
          </div>
          <div class="stat">
            <div class="k">性质预填</div>
            <div class="v" style="font-size: 22px">{{ fmtRate(task.naturePrefillRate) }}</div>
            <div class="f">规则命中比例</div>
          </div>
          <div class="stat">
            <div class="k">词表命中</div>
            <div class="v" style="font-size: 22px">{{ fmtRate(task.vocabMatchRate) }}</div>
            <div class="f">方名识别比例</div>
          </div>
        </div>

        <section class="card">
          <div class="card-h">
            <h2>任务字段</h2>
            <span class="sub">GET /admin/import-tasks/{id}（不含 tableCount）</span>
          </div>
          <div class="tbl-wrap">
            <table class="tbl">
              <thead>
                <tr>
                  <th>字段</th>
                  <th>值</th>
                  <th>说明</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="f in taskFields" :key="f.k">
                  <td class="mono nowrap">{{ f.k }}</td>
                  <td>
                    <span :class="f.mono ? 'mono' : ''">{{ f.v }}</span>
                  </td>
                  <td class="muted small">{{ f.note }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <div class="note mt">
            <span class="i">i</span>
            <div>任务详情接口<b>不含</b> tableCount；表格转换数只在「导入报告」里有。</div>
          </div>
        </section>
      </template>

      <!-- 报告 -->
      <template v-else-if="tab === 'report'">
        <StateBlock :loading="reportLoading" :error="reportError" @retry="loadReport">
          <template v-if="report">
            <section class="card">
              <div class="card-h">
                <h2>七项门禁</h2>
                <span class="sub">值是结论文本，不是布尔</span>
              </div>
              <div class="gates">
                <div v-for="(text, name) in report.gates" :key="name" class="gate">
                  <span class="g-name">{{ name }}</span>
                  <span class="g-text">{{ text }}</span>
                  <span class="badge" :class="gateTone(text)">{{ gateLabel(text) }}</span>
                </div>
              </div>
              <div v-if="report.structureWarning" class="note warn mt">
                <span class="i">!</span>
                <div>{{ report.structureWarning }}</div>
              </div>
            </section>

            <div class="grid c4" style="margin-top: 16px">
              <div class="stat">
                <div class="k">实际入库</div>
                <div class="v">{{ report.insertedUnits }}</div>
                <div class="f">共解析 {{ report.totalUnits }}</div>
              </div>
              <div class="stat">
                <div class="k">挂起未入库</div>
                <div class="v">{{ report.suspendedUnits }}</div>
                <div class="f">碰撞组 {{ report.collisionGroups }} × 2</div>
              </div>
              <div class="stat">
                <div class="k">真表格转单元</div>
                <div class="v">{{ report.tableCount }}</div>
                <div class="f">txt 恒为 0</div>
              </div>
              <div class="stat">
                <div class="k">未确认碰撞</div>
                <div class="v">{{ report.collisionPendingCount }}</div>
                <div class="f">确认前不入库</div>
              </div>
            </div>

            <section v-if="report.sourceFormat === 'md'" class="card" style="margin-top: 16px">
              <div class="card-h">
                <h2>原文一致性（md ↔ 申请原文）</h2>
                <span class="sub">只比汉字序列，标点与 # 号不算差异</span>
              </div>
              <div class="mdline">
                <span class="badge" :class="mdTone">{{ mdLabel }}</span>
                <span v-if="report.mdDiff" class="small muted">
                  md {{ report.mdDiff.mdChars }} 字 · 原文 {{ report.mdDiff.sourceChars }} 字
                </span>
              </div>
              <details v-if="report.mdDiff && report.mdDiff.hunks.length" class="diffs" open>
                <summary>差异 {{ report.mdDiff.hunks.length }} 处</summary>
                <div v-for="(h, i) in report.mdDiff.hunks" :key="i" class="diff">
                  <div class="d-at">第 {{ h.at }} 个汉字起</div>
                  <div v-if="h.before" class="d-ctx">…{{ h.before }}</div>
                  <div class="d-row"><span class="d-k">md</span><span class="d-v">{{ h.md || '（缺）' }}</span></div>
                  <div class="d-row"><span class="d-k">原文</span><span class="d-v">{{ h.source || '（缺）' }}</span></div>
                </div>
                <div v-if="report.mdDiff.truncated" class="small muted mt">差异较多，只列出前 10 处。</div>
              </details>
              <div class="note mt" :class="canAcceptMd ? 'warn' : ''">
                <span class="i">{{ canAcceptMd ? '!' : 'i' }}</span>
                <div>
                  <template v-if="report.mdVerified === true">
                    转换后的 md 与申请原文逐字一致（只比汉字），可以放心入库。
                  </template>
                  <template v-else-if="report.mdVerified === null">
                    未做一致性校验：底本未关联申请原文，或该申请没有携带原文，无从比较。
                  </template>
                  <template v-else>
                    差异不影响入库时可「知悉风险仍导入」：不重传底本，只置确认标记后重跑，动作写审计。
                    <button
                      v-if="canAcceptMd"
                      class="btn sm"
                      type="button"
                      style="margin-left: 8px"
                      :disabled="accepting"
                      @click="acceptOpen = true"
                    >知悉风险仍导入</button>
                  </template>
                </div>
              </div>
            </section>

            <section class="card">
              <div class="card-h">
                <h2>性质分布</h2>
                <span class="sub">source_nature 计数</span>
              </div>
              <div v-if="natureEntries.length" class="chips">
                <span v-for="[k, v] in natureEntries" :key="k" class="chip">
                  {{ k }} <b style="margin-left: 6px">{{ v }}</b>
                </span>
              </div>
              <div v-else class="muted small">没有任何单元</div>
            </section>

            <section class="card">
              <div class="card-h">
                <h2>未命中词表的方名</h2>
                <span class="sub">{{ report.unmatchedFormulas.length }} 个</span>
              </div>
              <div v-if="report.unmatchedFormulas.length" class="chips">
                <span v-for="f in report.unmatchedFormulas" :key="f" class="chip">{{ f }}</span>
              </div>
              <div v-else class="muted small">全部命中词表</div>
              <div v-if="report.unmatchedFormulas.length" class="note warn mt">
                <span class="i">!</span>
                <div>
                  这些方名不在词表里。补方名词表后需<b>重新导入</b>才能生效
                  —— 它们对应的组成与剂量目前是空的，组成匹配题与类方比较会没有数据。
                </div>
              </div>
            </section>

            <!-- 药味与词表口径（FR-814）：与「待校对项」第四类同源 -->
            <div class="grid c4" style="margin-top: 16px">
              <div class="stat">
                <div class="k">药味匹配率</div>
                <div class="v">{{ report.herbMatchRate === null ? '—' : fmtRate(report.herbMatchRate) }}</div>
                <div class="f">已入表 ÷ 抽到的药味</div>
              </div>
              <div class="stat">
                <div class="k">药味未匹配</div>
                <div class="v">{{ report.herbUnmatchedCount }}</div>
                <div class="f">条数，与队列一致</div>
              </div>
              <div class="stat">
                <div class="k">方名未匹配</div>
                <div class="v">{{ report.formulaUnmatchedCount }}</div>
                <div class="f">与「实体未匹配」一致</div>
              </div>
              <div class="stat">
                <div class="k">词表修订号</div>
                <div class="v">{{ report.vocabRevision ?? '—' }}</div>
                <div class="f">当前 {{ report.currentVocabRevision }}</div>
              </div>
            </div>
          </template>
        </StateBlock>
      </template>

      <!-- 待校对 -->
      <template v-else-if="tab === 'review'">
        <section class="card">
          <div class="card-h">
            <h2>待校对项</h2>
            <span class="sub">GET /admin/import-tasks/{id}/review-items</span>
            <span class="spacer"></span>
            <select v-model="reviewType" class="select" style="width: 170px; height: 30px" @change="loadReview(1)">
              <option value="">四类全部</option>
              <option value="nature">性质未确认</option>
              <option value="entity">实体未匹配</option>
              <option value="herb">药味未匹配</option>
              <option value="collision">碰撞挂起</option>
            </select>
          </div>

          <StateBlock
            :loading="reviewLoading"
            :error="reviewError"
            :empty="!review.list.length"
            empty-text="这一类没有待校对项"
            @retry="loadReview(reviewPage)"
          >
            <div class="tbl-wrap">
              <table class="tbl">
                <thead>
                  <tr>
                    <th style="width: 1%">类型</th>
                    <th>定位</th>
                    <th>摘要</th>
                    <th>为什么进队列</th>
                    <th style="width: 1%" class="nowrap">操作</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="it in review.list" :key="it.type + it.targetId + it.ref">
                    <td class="nowrap">
                      <span class="badge" :class="typeTone(it.type)">{{ it.label }}</span>
                    </td>
                    <td>
                      <div class="cell-main">{{ it.ref }}</div>
                      <div class="cell-sub mono">{{ shortId(it.targetId) }}</div>
                    </td>
                    <td style="max-width: 360px">{{ it.excerpt }}</td>
                    <td class="muted small">{{ it.reason }}</td>
                    <td class="nowrap">
                      <button
                        v-if="it.type === 'nature'"
                        class="btn sm primary"
                        type="button"
                        @click="openFix(it)"
                      >
                        修正性质
                      </button>
                      <template v-else-if="it.type === 'herb'">
                        <button class="btn sm primary" type="button" @click="openVocab(it, 'confirm')">
                          确认新实体
                        </button>
                        <button class="btn sm" type="button" @click="openVocab(it, 'alias')">
                          登记别名
                        </button>
                        <button class="btn sm" type="button" @click="openVocab(it, 'reject')">
                          标为噪声
                        </button>
                      </template>
                      <button
                        v-else-if="it.type === 'collision'"
                        class="btn sm primary"
                        type="button"
                        @click="openCollision(it)"
                      >
                        处置碰撞
                      </button>
                      <span v-else class="muted small" :title="noActionHint(it.type)">—</span>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </StateBlock>

          <Pager
            v-model:page="reviewPage"
            v-model:size="reviewSize"
            :total="reviewTotal"
            :loading="reviewLoading"
            @update:page="loadReview"
          />

          <div class="note mt">
            <span class="i">i</span>
            <div>
              「性质未确认」直接改（<code>PATCH /admin/units/{id}</code>）；「药味未匹配」可在本页
              确认新实体、登记别名或标为噪声（词表修订号 +1，立即生效）；「碰撞挂起」处置后才入库，
              处置前这两条单元不在库里。实体未匹配要补方名词表后重新导入。
            </div>
          </div>
        </section>
      </template>

      <!-- 抽样 -->
      <template v-else>
        <StateBlock :loading="samplingLoading" :error="samplingError" @retry="loadSampling">
          <template v-if="sampling">
            <div class="grid c4">
              <div class="stat">
                <div class="k">抽样比例</div>
                <div class="v">{{ sampling.ratio }}<small>%</small></div>
                <div class="f">最少 {{ sampling.minCount }} 条</div>
              </div>
              <div class="stat">
                <div class="k">样本数</div>
                <div class="v">{{ sampling.sampleCount }}</div>
                <div class="f">实际抽出</div>
              </div>
              <div class="stat">
                <div class="k">已修正样本</div>
                <div class="v">{{ sampling.errorCount }}</div>
                <div class="f">抽样后被改过的</div>
              </div>
              <div class="stat">
                <div class="k">错误率</div>
                <div class="v" style="font-size: 22px">{{ fmtRate(sampling.errorRate) }}</div>
                <div class="f">0～100，两位小数</div>
              </div>
            </div>

            <section class="card">
              <div class="card-h">
                <h2>样本清单</h2>
                <span class="sub">{{ sampling.status }}</span>
                <span class="spacer"></span>
                <span class="small muted">
                  创建 {{ fmtTime(sampling.createdAt) }}
                  <template v-if="sampling.finishedAt"> · 完成 {{ fmtTime(sampling.finishedAt) }}</template>
                </span>
              </div>
              <div class="tbl-wrap">
                <table class="tbl">
                  <thead>
                    <tr>
                      <th>章节</th>
                      <th class="num">序号</th>
                      <th>性质</th>
                      <th>单元</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr v-for="s in sampling.sample" :key="s.unitId">
                      <td>{{ s.chapterName }}</td>
                      <td class="num">{{ s.seq }}</td>
                      <td><span class="badge line">{{ s.sourceNature || '—' }}</span></td>
                      <td class="mono small muted">{{ s.unitId }}</td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </section>
          </template>

          <template v-else>
            <section class="card">
              <div class="card-h">
                <h2>创建抽样</h2>
                <span class="sub">POST /admin/import-tasks/{id}/sampling</span>
              </div>
              <div v-if="samplingNotCreated" class="note" style="margin-bottom: 14px">
                <span class="i">i</span>
                <div>这个任务还没有创建过抽样。抽样用于事后质检：系统随机抽一部分单元，让管理员复核。</div>
              </div>
              <div class="filters">
                <div class="field">
                  <label for="ratio">抽样比例（10～100，%）</label>
                  <input id="ratio" v-model.number="ratio" class="input" type="number" min="10" max="100" />
                </div>
                <div class="field">
                  <label for="min">最少条数（≥100）</label>
                  <input id="min" v-model.number="minCount" class="input" type="number" min="100" />
                </div>
                <button class="btn primary" type="button" :disabled="creating" @click="doCreateSampling">
                  {{ creating ? '创建中…' : '创建抽样' }}
                </button>
              </div>
              <div class="hint" style="margin-top: 8px">
                任务必须已完成；抽取范围没有单元时后端返回 <code>3002</code>。
              </div>
            </section>
          </template>
        </StateBlock>
      </template>
    </template>
  </StateBlock>

  <!-- 修正性质 -->
  <Modal v-if="fixing" title="修正单元性质" width="520px" @close="fixing = null">
    <div class="note">
      <span class="i">i</span>
      <div>
        只改正文以外的属性。三项至少给一项；没变化后端不会写留痕（<code>changed</code> 为空数组）。
      </div>
    </div>
    <dl class="kv">
      <dt>单元</dt>
      <dd class="mono">{{ fixing.targetId }}</dd>
      <dt>定位</dt>
      <dd>{{ fixing.ref }}</dd>
      <dt>摘要</dt>
      <dd class="small">{{ fixing.excerpt }}</dd>
    </dl>
    <div class="field">
      <label for="nat">性质 sourceNature</label>
      <select id="nat" v-model="patchNature" class="select">
        <option value="">（不修改）</option>
        <option v-for="n in SOURCE_NATURES" :key="n" :value="n">{{ n }}</option>
      </select>
    </div>
    <div class="field">
      <label for="seq">篇内序号 seq（可选）</label>
      <input id="seq" v-model.number="patchSeq" class="input" type="number" min="1" placeholder="不改请留空" />
      <div class="hint">序号从 1 起；被占用会返回 1001。</div>
    </div>
    <div v-if="patchError" class="note err">
      <span class="i">!</span>
      <div>{{ patchError }}</div>
    </div>
    <template #footer>
      <button class="btn" type="button" @click="fixing = null">取消</button>
      <button class="btn primary" type="button" :disabled="patchSaving || !patchNature" @click="doPatch">
        {{ patchSaving ? '保存中…' : '保存修正' }}
      </button>
    </template>
  </Modal>

  <!-- 药味：确认新实体／登记别名／标为噪声 -->
  <Modal
    v-if="vocabOpen"
    :title="
      vocabMode === 'confirm' ? '确认新实体' : vocabMode === 'alias' ? '登记别名' : '标为噪声'
    "
    width="520px"
    @close="vocabOpen = null"
  >
    <div class="note">
      <span class="i">i</span>
      <div>
        三种动作都写审计并把 <b>词表修订号 +1</b>，改完立即生效，不必重启或重导。
        <template v-if="vocabMode === 'alias'">
          别名只建立指向，不新增实体；规范名必须已在词表中。
        </template>
        <template v-else-if="vocabMode === 'reject'">
          标为噪声会写入停用表，下轮不再进队列，且不会被词表种子复活。
        </template>
        <template v-else>同一归一值只能有一条规范名，重复入表会被拒绝。</template>
      </div>
    </div>
    <dl class="kv">
      <dt>定位</dt>
      <dd>{{ vocabOpen.ref }}</dd>
      <dt>摘要</dt>
      <dd class="small">{{ vocabOpen.excerpt }}</dd>
    </dl>
    <div class="field">
      <label for="vname">{{ vocabMode === 'alias' ? '别名' : '名称' }}</label>
      <input id="vname" v-model="vocabName" class="input" type="text" />
    </div>
    <div v-if="vocabMode === 'alias'" class="field">
      <label for="vcanon">指向的规范名</label>
      <input id="vcanon" v-model="vocabCanonical" class="input" type="text" placeholder="必须是词表里已有的药味" />
    </div>
    <div v-if="vocabMode === 'reject'" class="field">
      <label for="vreason">原因（可选）</label>
      <input id="vreason" v-model="vocabReason" class="input" type="text" placeholder="例如：煎服法用语" />
    </div>
    <div v-if="vocabError" class="note err">
      <span class="i">!</span>
      <div>{{ vocabError }}</div>
    </div>
    <template #footer>
      <button class="btn" type="button" @click="vocabOpen = null">取消</button>
      <button
        class="btn primary"
        type="button"
        :disabled="vocabSaving || !vocabName || (vocabMode === 'alias' && !vocabCanonical)"
        @click="doVocab"
      >
        {{ vocabSaving ? '提交中…' : '确认' }}
      </button>
    </template>
  </Modal>

  <!-- 碰撞处置 -->
  <Modal v-if="collisionOpen" title="处置碰撞" width="560px" @close="collisionOpen = null">
    <div class="note warn">
      <span class="i">!</span>
      <div>
        挂起的两条单元在处置前<b>都不在库里</b>：确认合并只收一条，保留两条收两条（标注同形异义），
        判为噪声两条都不收。处置后队列计数归零，同一条不能处置两次。
      </div>
    </div>
    <dl class="kv">
      <dt>碰撞</dt>
      <dd class="mono">{{ collisionOpen.targetId }}</dd>
      <dt>两值</dt>
      <dd>{{ collisionOpen.ref }}</dd>
    </dl>
    <div class="field">
      <label for="cact">处置动作</label>
      <select id="cact" v-model="collisionAction" class="select">
        <option value="确认合并">确认合并（视为重复，只收一条）</option>
        <option value="保留两条">保留两条（同形异义，两条都收）</option>
        <option value="判为噪声">判为噪声（两条都不收）</option>
      </select>
    </div>
    <div class="field">
      <label for="cnote">备注（可选）</label>
      <input id="cnote" v-model="collisionNote" class="input" type="text" />
    </div>
    <div v-if="collisionError" class="note err">
      <span class="i">!</span>
      <div>{{ collisionError }}</div>
    </div>
    <template #footer>
      <button class="btn" type="button" @click="collisionOpen = null">取消</button>
      <button class="btn primary" type="button" :disabled="collisionSaving" @click="doCollision">
        {{ collisionSaving ? '提交中…' : '确认处置' }}
      </button>
    </template>
  </Modal>

  <!-- 知悉原文差异仍导入 -->
  <Modal v-if="acceptOpen" title="知悉风险仍导入" width="520px" @close="acceptOpen = false">
    <div class="note warn">
      <span class="i">!</span>
      <div>
        转换后的 md 与申请原文有
        <b>{{ report?.mdDiff?.hunks?.length ?? 0 }}</b> 处汉字差异。
        确认这些差异不影响入库后再继续——底本不会重传，只置确认标记后重跑，本次动作记入审计。
      </div>
    </div>
    <dl class="kv">
      <dt>任务</dt>
      <dd class="mono">{{ task?.taskId }}</dd>
      <dt>md 字数 / 原文字数</dt>
      <dd>{{ report?.mdDiff?.mdChars ?? '—' }} / {{ report?.mdDiff?.sourceChars ?? '—' }}</dd>
    </dl>
    <template #footer>
      <button class="btn" type="button" @click="acceptOpen = false">取消</button>
      <button class="btn primary" type="button" :disabled="accepting" @click="doAcceptMd">
        {{ accepting ? '提交中…' : '确认并导入' }}
      </button>
    </template>
  </Modal>

  <!-- 重试确认 -->
  <Modal v-if="retryOpen" title="重试导入" width="520px" @close="retryOpen = false">
    <div class="note warn">
      <span class="i">!</span>
      <div>
        重试会先<b>清掉这本书已写入的半成品内容</b>，再用同一份底本重跑整批。
        只有失败状态的任务可以重试；底本文件若已被清理会返回 3005。
      </div>
    </div>
    <dl class="kv">
      <dt>任务</dt>
      <dd class="mono">{{ task?.taskId }}</dd>
      <dt>失败环节</dt>
      <dd>{{ task?.errorKind || '—' }} {{ task?.stage ? `（${task.stage}）` : '' }}</dd>
    </dl>
    <template #footer>
      <button class="btn" type="button" @click="retryOpen = false">取消</button>
      <button class="btn primary" type="button" :disabled="retrying" @click="doRetry">
        {{ retrying ? '重试中…' : '确认重试' }}
      </button>
    </template>
  </Modal>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import Modal from '../components/Modal.vue'
import Pager from '../components/Pager.vue'
import StateBlock from '../components/StateBlock.vue'
import {
  cancelImportTask,
  confirmVocabItem,
  createSampling,
  getImportReport,
  getImportTask,
  getSampling,
  listReviewItems,
  patchUnit,
  registerVocabAlias,
  rejectVocabItem,
  resolveCollision,
  retryImportTask,
  SOURCE_NATURES,
  type CollisionAction,
  type ImportReport,
  type ImportTask,
  type Page,
  type ReviewItem,
  type ReviewType,
  type SamplingTask,
  type SourceNature
} from '../api/admin'
import { ApiError, ERR } from '../api/client'
import { fmtRate, fmtTime, gateTone, toneOf } from '../lib/format'
import { toastErr, toastOk } from '../lib/toast'

/* 任务号从 hash 里取：#/task/<id>?tab=review */
const taskId = (() => {
  const raw = location.hash.replace(/^#/, '')
  const [pathPart, qs] = raw.split('?')
  const id = pathPart.split('/').filter(Boolean)[1] || ''
  const tab = new URLSearchParams(qs || '').get('tab')
  return { id: decodeURIComponent(id), initialTab: tab }
})()

type TabKey = 'overview' | 'report' | 'review' | 'sampling'
const TABS: { key: TabKey; label: string }[] = [
  { key: 'overview', label: '概览' },
  { key: 'report', label: '导入报告' },
  { key: 'review', label: '待校对项' },
  { key: 'sampling', label: '抽样质检' }
]

const tab = ref<TabKey>(
  TABS.some((t) => t.key === taskId.initialTab) ? (taskId.initialTab as TabKey) : 'overview'
)

/* 任务与报告 */
const loading = ref(true)
const error = ref('')
const traceId = ref('')
const task = ref<ImportTask | null>(null)

const report = ref<ImportReport | null>(null)
const reportLoading = ref(false)
const reportError = ref('')

const retrying = ref(false)
const retryOpen = ref(false)
const cancelling = ref(false)

/* 原文一致性校验（FR-822）：差异可展开，确认后仍可导入 */
const accepting = ref(false)
const acceptOpen = ref(false)
const canAcceptMd = computed(
  () => report.value?.mdVerified === false && !report.value?.mdAcknowledged
)
const mdLabel = computed(() => {
  const r = report.value
  if (!r) return '—'
  if (r.mdVerified === true) return '一致'
  if (r.mdVerified === null) return '未校验'
  return r.mdAcknowledged ? '有差异，已确认' : '有差异'
})
const mdTone = computed(() => {
  const r = report.value
  if (!r) return 'line'
  if (r.mdVerified === true) return 'ok'
  if (r.mdVerified === null) return 'warn'
  return r.mdAcknowledged ? 'warn' : 'err'
})

/* 执行中：排队或"…中"都算运行中（FR-851／855） */
const isRunning = computed(
  () =>
    task.value != null &&
    (task.value.status === '排队' || task.value.status.endsWith('中'))
)
const percent = computed(() => {
  const total = task.value?.progressTotal || 0
  if (!total) return task.value?.status === '排队' ? 0 : 10
  return Math.min(100, Math.round(((task.value?.progressDone || 0) * 100) / total))
})
const progressText = computed(() => {
  const t = task.value
  if (!t) return ''
  if (!t.progressTotal) return t.status
  return `${t.stage || t.status} ${t.progressDone}/${t.progressTotal}`
})
let pollTimer: number | undefined
function startPolling() {
  if (pollTimer) return
  pollTimer = window.setInterval(async () => {
    await loadTask()
    if (!isRunning.value) stopPolling()
  }, 2000)
}
function stopPolling() {
  if (pollTimer) {
    window.clearInterval(pollTimer)
    pollTimer = undefined
  }
}
onBeforeUnmount(stopPolling)

async function doCancel() {
  cancelling.value = true
  try {
    const r = await cancelImportTask(taskId.id)
    toastOk(r.status === '已取消' ? '已取消' : '已请求取消，等待检查点停止')
    await loadTask()
  } catch (e) {
    const err = e as ApiError
    toastErr(err.code === ERR.BAD_STATE ? `不能取消：${err.message}` : err.message)
  } finally {
    cancelling.value = false
  }
}

/* 待校对 */
const review = ref<Page<ReviewItem>>({ list: [], total: 0, page: 1, size: 20 })
const reviewType = ref<ReviewType | ''>('')
const reviewPage = ref(1)
const reviewSize = ref(20)
const reviewLoading = ref(false)
const reviewError = ref('')
const reviewTotal = computed(() => review.value.total)

/* 修正弹窗 */
const fixing = ref<ReviewItem | null>(null)
const patchNature = ref<SourceNature | ''>('')
const patchSeq = ref<number | ''>('')
const patchSaving = ref(false)
const patchError = ref('')

/* 药味运营弹窗：确认新实体／登记别名／标为噪声（FR-812） */
const vocabOpen = ref<ReviewItem | null>(null)
const vocabMode = ref<'confirm' | 'alias' | 'reject'>('confirm')
const vocabName = ref('')
const vocabCanonical = ref('')
const vocabReason = ref('')
const vocabSaving = ref(false)
const vocabError = ref('')

/* 碰撞处置弹窗：确认合并／保留两条／判为噪声（FR-817） */
const collisionOpen = ref<ReviewItem | null>(null)
const collisionAction = ref<CollisionAction>('确认合并')
const collisionNote = ref('')
const collisionSaving = ref(false)
const collisionError = ref('')

/* 抽样 */
const sampling = ref<SamplingTask | null>(null)
const samplingLoading = ref(false)
const samplingError = ref('')
const samplingNotCreated = ref(false)
const ratio = ref(10)
const minCount = ref(100)
const creating = ref(false)

const natureEntries = computed(() =>
  report.value ? Object.entries(report.value.natureCounts || {}) : []
)

const taskFields = computed(() =>
  task.value
    ? [
        { k: 'taskId', v: task.value.taskId, note: '任务标识', mono: true },
        { k: 'bookId', v: task.value.bookId, note: '所属书目', mono: true },
        { k: 'status', v: task.value.status, note: '排队/解析中/切分中/标注中/质检中/已完成/失败' },
        { k: 'stage', v: task.value.stage ?? 'null', note: '最后环节' },
        { k: 'errorKind', v: task.value.errorKind ?? 'null', note: '质检缺项/业务校验/系统错误' },
        { k: 'totalUnits', v: String(task.value.totalUnits), note: '解析出的单元数' },
        { k: 'dedupCount', v: String(task.value.dedupCount), note: '去重条数' },
        { k: 'fragmentCount', v: String(task.value.fragmentCount), note: '过短碎片数' },
        { k: 'naturePrefillRate', v: fmtRate(task.value.naturePrefillRate), note: '0～100' },
        { k: 'vocabMatchRate', v: fmtRate(task.value.vocabMatchRate), note: '0～100' },
        {
          k: 'collisionPendingCount',
          v: String(task.value.collisionPendingCount),
          note: '未确认碰撞组数'
        },
        { k: 'createdAt', v: fmtTime(task.value.createdAt), note: '带时区 ISO' },
        { k: 'startedAt', v: fmtTime(task.value.startedAt), note: '' },
        { k: 'finishedAt', v: fmtTime(task.value.finishedAt), note: '' }
      ]
    : []
)

function shortId(id: string): string {
  return id && id.length > 14 ? `${id.slice(0, 10)}…` : id
}

function typeTone(t: ReviewType) {
  return t === 'nature' ? 'warn' : t === 'herb' ? 'warn' : t === 'entity' ? 'err' : 'info'
}

function noActionHint(t: ReviewType): string {
  return t === 'entity'
    ? '方名不在词表：补方名词表后重新导入'
    : '这一类没有可直接执行的动作'
}

/** 队列里的 ref 形如「全虫 ×1」，取回名称本身 */
function nameOfRef(ref: string): string {
  return ref.replace(/\s*×\s*\d+$/, '').trim()
}

function openVocab(it: ReviewItem, mode: 'confirm' | 'alias' | 'reject') {
  vocabOpen.value = it
  vocabMode.value = mode
  vocabName.value = nameOfRef(it.ref)
  vocabCanonical.value = ''
  vocabReason.value = ''
  vocabError.value = ''
}

async function doVocab() {
  const target = vocabOpen.value
  if (!target) return
  vocabSaving.value = true
  vocabError.value = ''
  try {
    if (vocabMode.value === 'confirm') {
      const res = await confirmVocabItem({ type: 'herb', name: vocabName.value })
      toastOk(`已入表：${res.display}（词表修订 ${res.revision}）`)
    } else if (vocabMode.value === 'alias') {
      const res = await registerVocabAlias({
        type: 'herb',
        alias: vocabName.value,
        canonical: vocabCanonical.value
      })
      toastOk(`已登记别名 ${res.display}（词表修订 ${res.revision}）`)
    } else {
      const res = await rejectVocabItem({
        type: 'herb',
        name: vocabName.value,
        reason: vocabReason.value || undefined
      })
      toastOk(`已标为噪声 ${res.display}（词表修订 ${res.revision}）`)
    }
    vocabOpen.value = null
    await loadReview(reviewPage.value)
    void loadReport()
  } catch (e) {
    const err = e as ApiError
    if (err.code === ERR.DUPLICATE) vocabError.value = `重复入表：${err.message}`
    else if (err.code === ERR.BAD_STATE) vocabError.value = `当前状态不允许：${err.message}`
    else if (err.code === ERR.NOT_FOUND) vocabError.value = `规范名不存在：${err.message}`
    else vocabError.value = err.message
  } finally {
    vocabSaving.value = false
  }
}

function openCollision(it: ReviewItem) {
  collisionOpen.value = it
  collisionAction.value = '确认合并'
  collisionNote.value = ''
  collisionError.value = ''
}

async function doCollision() {
  const target = collisionOpen.value
  if (!target) return
  collisionSaving.value = true
  collisionError.value = ''
  try {
    const res = await resolveCollision(
      taskId.id,
      target.targetId,
      collisionAction.value,
      collisionNote.value || undefined
    )
    toastOk(`已处置为「${res.verdict}」，补写入库 ${res.insertedUnits} 条`)
    collisionOpen.value = null
    await loadReview(reviewPage.value)
    void loadReport()
  } catch (e) {
    collisionError.value = (e as ApiError).message
  } finally {
    collisionSaving.value = false
  }
}

/** 门禁结论是自由文本：这里只归纳成一个短词给徽章用，原文仍完整显示在中间列 */
function gateLabel(text: string): string {
  if (/不通过|失败/.test(text)) return '不通过'
  if (/告警/.test(text)) return '有告警'
  if (/挂起/.test(text)) return '有挂起'
  if (/未计算/.test(text)) return '未计算'
  if (/待人工|待确认/.test(text)) return '待确认'
  if (/无\s*$/.test(text)) return '无'
  return '通过'
}

function back() {
  location.hash = '/task'
}

function switchTab(k: TabKey) {
  tab.value = k
  if (k === 'report' && !report.value) void loadReport()
  if (k === 'review' && !review.value.list.length) void loadReview(1)
  if (k === 'sampling') void loadSampling()
}

async function loadTask() {
  loading.value = true
  error.value = ''
  traceId.value = ''
  try {
    task.value = await getImportTask(taskId.id)
    if (isRunning.value) startPolling()
    else stopPolling()
  } catch (e) {
    const err = e as ApiError
    error.value = err.code === ERR.NOT_FOUND ? '任务不存在或已删除' : err.message
    traceId.value = err.traceId || ''
  } finally {
    loading.value = false
  }
}

async function loadReport() {
  reportLoading.value = true
  reportError.value = ''
  try {
    report.value = await getImportReport(taskId.id)
  } catch (e) {
    reportError.value = (e as ApiError).message
  } finally {
    reportLoading.value = false
  }
}

async function loadReview(page = reviewPage.value) {
  reviewLoading.value = true
  reviewError.value = ''
  try {
    const res = await listReviewItems(taskId.id, {
      type: reviewType.value,
      page,
      size: reviewSize.value
    })
    review.value = res
    reviewPage.value = res.page
  } catch (e) {
    reviewError.value = (e as ApiError).message
    review.value = { list: [], total: 0, page: 1, size: reviewSize.value }
  } finally {
    reviewLoading.value = false
  }
}

async function loadSampling() {
  samplingLoading.value = true
  samplingError.value = ''
  samplingNotCreated.value = false
  try {
    sampling.value = await getSampling(taskId.id)
  } catch (e) {
    const err = e as ApiError
    if (err.code === ERR.NOT_FOUND) {
      // 3001 在这里的语义是「尚未创建抽样」，不是故障
      sampling.value = null
      samplingNotCreated.value = true
    } else {
      samplingError.value = err.message
    }
  } finally {
    samplingLoading.value = false
  }
}

async function reloadAll() {
  await loadTask()
  if (tab.value === 'report') await loadReport()
  if (tab.value === 'review') await loadReview(reviewPage.value)
  if (tab.value === 'sampling') await loadSampling()
}

function openRetry() {
  retryOpen.value = true
}

async function doRetry() {
  retrying.value = true
  try {
    await retryImportTask(taskId.id)
    toastOk('已重新排队')
    retryOpen.value = false
    await reloadAll()
  } catch (e) {
    const err = e as ApiError
    toastErr(err.code === ERR.BAD_STATE ? `不能重试：${err.message}` : err.message)
  } finally {
    retrying.value = false
  }
}

/** 知悉原文差异仍导入（FR-822）：只置确认标记后重跑，底本不重传 */
async function doAcceptMd() {
  accepting.value = true
  try {
    await retryImportTask(taskId.id, true)
    toastOk('已确认差异，重新排队')
    acceptOpen.value = false
    await reloadAll()
  } catch (e) {
    const err = e as ApiError
    toastErr(err.code === ERR.BAD_STATE ? `不能重试：${err.message}` : err.message)
  } finally {
    accepting.value = false
  }
}

function openFix(it: ReviewItem) {
  fixing.value = it
  patchNature.value = ''
  patchSeq.value = ''
  patchError.value = ''
}

async function doPatch() {
  const target = fixing.value
  if (!target) return
  const payload: { sourceNature?: SourceNature; seq?: number } = {}
  if (patchNature.value) payload.sourceNature = patchNature.value as SourceNature
  if (patchSeq.value !== '' && patchSeq.value !== null) payload.seq = Number(patchSeq.value)
  if (!payload.sourceNature && payload.seq === undefined) {
    patchError.value = '至少改一项'
    return
  }
  patchSaving.value = true
  patchError.value = ''
  try {
    const res = await patchUnit(target.targetId, payload)
    if (res.changed.length) {
      toastOk(`已保存：${res.changed.join('、')}`)
    } else {
      toastOk('内容无变化，未写留痕')
    }
    fixing.value = null
    await loadReview(reviewPage.value)
    void loadReport()
  } catch (e) {
    patchError.value = (e as ApiError).message
  } finally {
    patchSaving.value = false
  }
}

async function doCreateSampling() {
  creating.value = true
  try {
    sampling.value = await createSampling(taskId.id, Number(ratio.value), Number(minCount.value))
    samplingNotCreated.value = false
    toastOk('抽样已创建')
  } catch (e) {
    const err = e as ApiError
    if (err.code === ERR.EMPTY_SCOPE) toastErr('没有可抽样的单元（3002）')
    else if (err.code === ERR.BAD_STATE) toastErr(`任务未完成，不能抽样：${err.message}`)
    else toastErr(err.message)
  } finally {
    creating.value = false
  }
}

onMounted(async () => {
  await loadTask()
  // 报告是概览之外最常看的一屏，先预取，切 tab 时不再等
  if (task.value) {
    void loadReport()
    void loadReview(1)
  }
})
</script>
