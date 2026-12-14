import React, {
  useCallback,
  useEffect,
  useId,
  useMemo,
  useRef,
  useState,
} from 'react';
import { findExcerpts, type Excerpt } from '../chat/excerpts';
import { t } from '../i18n';
import type { WhaleChatSession } from '../screens/WhaleChatScreen';
import './ContextPicker.css';

const MAX_SELECTED = 6;

export interface ContextPickerProps {
  sessions: WhaleChatSession[];
  activeId: string;
  onInsert: (items: Excerpt[]) => void;
  onClose: () => void;
}

export function ContextPicker({
  sessions,
  activeId,
  onInsert,
  onClose,
}: ContextPickerProps) {
  const [visible, setVisible] = useState(30);
  const [query, setQuery] = useState('');
  const [selectedMap, setSelectedMap] = useState<Map<string, Excerpt>>(
    () => new Map()
  );
  const [expandedKeys, setExpandedKeys] = useState<Set<string>>(
    () => new Set()
  );
  const [limitNotice, setLimitNotice] = useState(false);
  const [showSelectedOnly, setShowSelectedOnly] = useState(false);

  const dialogRef = useRef<HTMLDivElement | null>(null);
  const searchInputRef = useRef<HTMLInputElement | null>(null);
  const previousFocusRef = useRef<HTMLElement | null>(null);

  const titleId = useId();
  const descId = useId();

  const results = useMemo(
    () => findExcerpts(sessions, activeId, query),
    [sessions, activeId, query]
  );

  const selectedItems = useMemo(
    () => Array.from(selectedMap.values()),
    [selectedMap]
  );
  const selectedCount = selectedItems.length;
  const isAtLimit = selectedCount >= MAX_SELECTED;

  useEffect(() => {
    previousFocusRef.current =
      document.activeElement instanceof HTMLElement
        ? document.activeElement
        : null;

    const frame = window.requestAnimationFrame(() => {
      dialogRef.current?.focus();
    });

    const originalOverflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';

    return () => {
      window.cancelAnimationFrame(frame);
      document.body.style.overflow = originalOverflow;
      previousFocusRef.current?.focus();
    };
  }, []);

  useEffect(() => {
    if (!limitNotice) return;
    const timer = window.setTimeout(() => setLimitNotice(false), 2400);
    return () => window.clearTimeout(timer);
  }, [limitNotice]);

  const handleKeyDown = useCallback(
    (event: React.KeyboardEvent<HTMLDivElement>) => {
      if (event.key === 'Escape') {
        event.stopPropagation();
        onClose();
        return;
      }

      if (event.key !== 'Tab') return;
      const container = dialogRef.current;
      if (!container) return;

      const focusables = container.querySelectorAll<HTMLElement>(
        'button:not([disabled]), input:not([disabled]), [tabindex]:not([tabindex="-1"])'
      );
      if (focusables.length === 0) return;

      const first = focusables[0];
      const last = focusables[focusables.length - 1];

      if (event.shiftKey && document.activeElement === first) {
        event.preventDefault();
        last.focus();
      } else if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault();
        first.focus();
      }
    },
    [onClose]
  );

  const toggleSelect = useCallback((item: Excerpt) => {
    const next = new Map(selectedMap);
    if (next.has(item.key)) next.delete(item.key);
    else if (next.size >= MAX_SELECTED) {
      setLimitNotice(true);
      return;
    } else next.set(item.key, item);
    setLimitNotice(false);
    setSelectedMap(next);
    if (next.size === 0) {
      setShowSelectedOnly(false);
    }
  }, [selectedMap]);

  const toggleExpand = useCallback((key: string) => {
    setExpandedKeys((prev) => {
      const next = new Set(prev);
      if (next.has(key)) {
        next.delete(key);
      } else {
        next.add(key);
      }
      return next;
    });
  }, []);

  const handleClearSelection = useCallback(() => {
    setSelectedMap(new Map());
    setLimitNotice(false);
    setShowSelectedOnly(false);
  }, []);

  const handleToggleSelectedOnly = useCallback(() => {
    if (selectedCount === 0) return;
    setShowSelectedOnly((prev) => !prev);
  }, [selectedCount]);

  const handleExitSelectedOnly = useCallback(() => {
    setShowSelectedOnly(false);
    window.requestAnimationFrame(() => {
      searchInputRef.current?.focus();
    });
  }, []);

  const handleInsert = useCallback(() => {
    if (selectedItems.length === 0) return;
    onInsert(selectedItems);
  }, [onInsert, selectedItems]);

  const handleBackdropClick = useCallback(
    (event: React.MouseEvent<HTMLDivElement>) => {
      if (event.target === event.currentTarget) {
        onClose();
      }
    },
    [onClose]
  );

  const hasQuery = query.trim().length > 0;
  const displayedItems = useMemo(
    () => (showSelectedOnly ? selectedItems : results.slice(0, visible)),
    [showSelectedOnly, selectedItems, results, visible]
  );

  return (
    <div
      className="ctxp-backdrop"
      onClick={handleBackdropClick}
      onKeyDown={handleKeyDown}
    >
      <div
        ref={dialogRef}
        tabIndex={-1}
        className="ctxp-sheet"
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-describedby={descId}
      >
        <div className="ctxp-handle-bar" aria-hidden="true">
          <span className="ctxp-handle" />
        </div>

        <header className="ctxp-header">
          <div className="ctxp-header-text">
            <h2 id={titleId} className="ctxp-title">
              {t('引用历史消息')}
            </h2>
            <p id={descId} className="ctxp-subtitle">
              {t('仅插入当前输入框草稿，不会自动发送')}
            </p>
          </div>
          <button
            type="button"
            className="ctxp-icon-btn"
            onClick={onClose}
            aria-label={t('关闭')}
          >
            <span aria-hidden="true">×</span>
          </button>
        </header>

        {showSelectedOnly ? (
          <div className="ctxp-review-bar">
            <span className="ctxp-review-text">
              {t('按选取顺序展示全部已选，不受当前搜索词限制')}
            </span>
            <button
              type="button"
              className="ctxp-review-back"
              onClick={handleExitSelectedOnly}
            >
              {hasQuery ? t('返回搜索') : t('返回全部')}
            </button>
          </div>
        ) : (
          <div className="ctxp-search-wrap">
            <label className="ctxp-sr-only" htmlFor="ctxp-search-input">
              {t('搜索全部会话内容')}
            </label>
            <input
              ref={searchInputRef}
              id="ctxp-search-input"
              type="search"
              className="ctxp-search-input"
              value={query}
              onKeyDown={event => {
                if (event.key === 'Enter' && !event.nativeEvent.isComposing) event.currentTarget.blur()
              }}
              enterKeyHint="search"
              onChange={(e) => { setQuery(e.target.value); setVisible(30); }}
              placeholder={t('搜索全部会话中的消息…')}
              autoComplete="off"
              spellCheck={false}
            />
            {hasQuery && (
              <button
                type="button"
                className="ctxp-search-clear"
                onClick={() => {
                  setQuery('');
                  searchInputRef.current?.focus();
                }}
                aria-label={t('清空搜索词')}
              >
                {t('清除')}
              </button>
            )}
          </div>
        )}

        <div className="ctxp-status-row" aria-live="polite">
          <button
            type="button"
            className={`ctxp-count-badge${
              showSelectedOnly ? ' ctxp-count-badge--active' : ''
            }`}
            onClick={handleToggleSelectedOnly}
            aria-pressed={showSelectedOnly}
            disabled={selectedCount === 0}
          >
            {showSelectedOnly ? t('仅看已选') : t('查看已选')} {selectedCount}/{MAX_SELECTED}
          </button>
          {limitNotice ? (
            <span className="ctxp-limit-tip">
              {t('最多可同时选择 6 条上下文')}
            </span>
          ) : showSelectedOnly ? (
            <span className="ctxp-result-meta">
              {t('共选中')} {selectedCount}
            </span>
          ) : (
            <span className="ctxp-result-meta">
              {t('匹配结果')} {results.length}
            </span>
          )}
          {selectedCount > 0 && (
            <button
              type="button"
              className="ctxp-text-btn"
              onClick={handleClearSelection}
            >
              {t('清空已选')}
            </button>
          )}
        </div>

        <div key={showSelectedOnly ? "review" : "results:" + query} className="ctxp-list" role="list">
          {displayedItems.length === 0 ? (
            <div className="ctxp-empty">
              <p className="ctxp-empty-title">
                {hasQuery
                  ? t('未找到匹配的会话片段')
                  : t('暂无可拾取的会话内容')}
              </p>
              <p className="ctxp-empty-desc">
                {hasQuery
                  ? t('请尝试更换关键词，已选内容仍会保留')
                  : t('在其他会话产生对话后，可在此跨会话引用')}
              </p>
            </div>
          ) : (
            displayedItems.map((item) => {
              const isSelected = selectedMap.has(item.key);
              const isExpanded = expandedKeys.has(item.key);
              const isLong = item.text.length > 36 || item.text.includes('\n');
              const disableSelect = !isSelected && isAtLimit;

              return (
                <article
                  key={item.key}
                  role="listitem"
                  className={`ctxp-card${isSelected ? ' ctxp-card--selected' : ''}`}
                >
                  <div className="ctxp-card-top">
                    <button
                      type="button"
                      className="ctxp-select-area"
                      onClick={() => toggleSelect(item)}
                      aria-pressed={isSelected}
                      aria-disabled={disableSelect}
                    >
                      <span
                        className={`ctxp-checkbox${isSelected ? ' ctxp-checkbox--checked' : ''}`}
                        aria-hidden="true"
                      >
                        {isSelected ? '✓' : ''}
                      </span>
                      <span className="ctxp-meta">
                        <span className="ctxp-session-title">
                          {item.title || t('未命名会话')}
                        </span>
                        <span className="ctxp-tags">
                          <span className="ctxp-tag">
                            {item.role === 'user' ? t('我') : t('助手')}
                          </span>
                          {item.current && (
                            <span className="ctxp-tag ctxp-tag--current">
                              {t('当前会话')}
                            </span>
                          )}
                        </span>
                      </span>
                      <span className={isExpanded ? 'ctxp-excerpt-text ctxp-excerpt-text--expanded' : 'ctxp-excerpt-text'}>
                        {item.text}
                      </span>
                    </button>
                  </div>

                  {isLong && (
                    <div className="ctxp-card-actions">
                      <button
                        type="button"
                        className="ctxp-expand-btn"
                        onClick={() => toggleExpand(item.key)}
                        aria-expanded={isExpanded}
                      >
                        {isExpanded ? t('收起全文') : t('查看全文')}
                      </button>
                    </div>
                  )}
                </article>
              );
            })
          )}
          {!showSelectedOnly && results.length > visible && (
            <button type="button" className="ctxp-text-btn" onClick={() => setVisible(n => n + 30)}>
              {t('显示更多消息')}
            </button>
          )}
        </div>

        <footer className="ctxp-footer">

          <div className="ctxp-footer-actions">
            <button
              type="button"
              className="ctxp-btn ctxp-btn--secondary"
              onClick={onClose}
            >
              {t('取消')}
            </button>
            <button
              type="button"
              className="ctxp-btn ctxp-btn--primary"
              onClick={handleInsert}
              disabled={selectedCount === 0}
            >
              {selectedCount > 0
                ? `${t('插入草稿')} (${selectedCount})`
                : t('插入草稿')}
            </button>
          </div>
        </footer>
      </div>
    </div>
  );
}
