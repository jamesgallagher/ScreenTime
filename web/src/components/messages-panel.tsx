import type { Kid, TodayKid } from '@screentime/schemas';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ArrowLeft, Loader2, MessageCircle, Plus, RefreshCw, Send } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { KidAvatar } from '@/components/kid-avatar';
import { Button } from '@/components/ui/button';
import { Card, CardContent } from '@/components/ui/card';
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '@/components/ui/dialog';
import { ApiError } from '@/lib/api';
import { useAuth } from '@/lib/auth';
import { whenText } from '@/lib/inbox';
import {
  answerLine,
  canSend,
  type Conversation,
  conversationItems,
  type ConversationView,
  fetchConversation,
  fetchConversations,
  fetchOlder,
  fetchReplyPresets,
  lastLine,
  markKidSeen,
  MESSAGE_MAX_LENGTH,
  type Message,
  mergeNewest,
  metaLine,
  sendMessage,
  withOlder,
} from '@/lib/messages';
import { isShared, poolLabel, poolsShown } from '@/lib/shared';
import { poolView } from '@/lib/today';
import { cn } from '@/lib/utils';
import { useKids } from '@/pages/kids';
import { useToday } from '@/pages/today';

function messageOf(err: unknown): string {
  return err instanceof ApiError ? err.message : 'Something went wrong. Try again.';
}

/** The Messages list, refreshed every 30 s like the rest of the Inbox. */
export function useConversations() {
  return useQuery({ queryKey: ['conversations'], queryFn: fetchConversations, refetchInterval: 30_000 });
}

function useReplyPresets() {
  return useQuery({ queryKey: ['reply-presets'], queryFn: fetchReplyPresets });
}

/** "Phone locked · Screens 45m left", the words of the Today card (docs/SPEC.md §12.13). */
function statusLine(kid: TodayKid | undefined): string | null {
  if (!kid) return null;
  const shared = isShared(kid);
  return poolsShown(kid)
    .map((pool) => {
      const name = poolLabel(pool.pool, shared);
      return pool.locked ? `${name} locked` : `${name} ${poolView(pool).status}`;
    })
    .join(' · ');
}

function Avatar({ kid, name, className }: { kid: Kid | undefined; name: string; className?: string }) {
  return (
    <KidAvatar
      name={name}
      color={kid?.avatarColor ?? '#475569'}
      form={kid && isShared(kid) ? 'tablet' : undefined}
      className={className}
    />
  );
}

function ConversationRow({
  conversation,
  kid,
  active,
  now,
  timeZone,
  onOpen,
}: {
  conversation: Conversation;
  kid: Kid | undefined;
  active: boolean;
  now: Date;
  timeZone: string;
  onOpen: () => void;
}) {
  const unseen = conversation.unseen > 0;
  return (
    <li>
      <button
        type="button"
        onClick={onOpen}
        aria-current={active || undefined}
        className={cn(
          'flex w-full items-center gap-3 rounded-xl px-3 py-3 text-left transition-colors hover:bg-surface-variant',
          active && 'bg-surface-variant',
        )}
      >
        <Avatar kid={kid} name={conversation.kidName} />
        <span className="min-w-0 flex-1">
          <span className="flex items-baseline justify-between gap-2">
            <span className={cn('truncate', unseen ? 'font-bold' : 'font-medium')}>{conversation.kidName}</span>
            <span className={cn('shrink-0 text-xs', unseen ? 'font-semibold text-primary' : 'text-muted')}>
              {whenText(conversation.last.createdAt, now, timeZone)}
            </span>
          </span>
          <span className="flex items-center gap-2">
            <span className={cn('truncate text-sm', unseen ? 'font-medium text-on-surface' : 'text-muted')}>
              {lastLine(conversation.last)}
            </span>
            {unseen && (
              <span className="size-2.5 shrink-0 rounded-full bg-primary">
                <span className="sr-only">{conversation.unseen} unseen</span>
              </span>
            )}
          </span>
        </span>
      </button>
    </li>
  );
}

function Bubble({ message, me, kidName, timeZone }: { message: Message; me: string; kidName: string; timeZone: string }) {
  const fromKid = message.sender === 'kid';
  const mine = !fromKid && message.byName === me;
  const answer = answerLine(message, kidName);
  return (
    <div className={cn('flex max-w-[75%] flex-col gap-1', fromKid ? 'self-start' : 'items-end self-end')}>
      <div
        className={cn(
          'px-4 py-2.5 text-[15px] leading-snug whitespace-pre-wrap',
          fromKid && 'rounded-[18px] rounded-bl-md border border-outline bg-surface',
          mine && 'rounded-[18px] rounded-br-md bg-primary text-on-primary',
          !fromKid && !mine && 'rounded-[18px] rounded-br-md bg-primary/15',
        )}
      >
        {message.question && <span className="mb-1 block text-[11px] font-bold tracking-wide opacity-80">YES / NO QUESTION</span>}
        {message.body}
      </div>
      <p className="px-1 text-xs text-muted">
        {metaLine(message, me, timeZone)}
        {answer && <span className="font-semibold text-on-surface"> · {answer}</span>}
        {message.question && !message.answer && ' · Waiting for an answer'}
      </p>
    </div>
  );
}

function Composer({ kidId, kidName }: { kidId: string; kidName: string }) {
  const queryClient = useQueryClient();
  const presets = useReplyPresets();
  const [body, setBody] = useState('');
  const [question, setQuestion] = useState(false);
  // One id per attempt, so a retry after an error is not sent twice; a new body gets a new id.
  const idRef = useRef(crypto.randomUUID());
  const send = useMutation({
    mutationFn: (text: string) => sendMessage({ id: idRef.current, kidId, body: text, question }),
    onSuccess: () => {
      idRef.current = crypto.randomUUID();
      setBody('');
      setQuestion(false);
      void queryClient.invalidateQueries({ queryKey: ['conversation', kidId] });
      void queryClient.invalidateQueries({ queryKey: ['conversations'] });
    },
  });
  const typed = (text: string) => {
    setBody(text);
    idRef.current = crypto.randomUUID();
    send.reset();
  };
  return (
    <div className="flex flex-col gap-3 border-t border-outline p-4">
      {(presets.data?.length ?? 0) > 0 && (
        <div className="flex flex-wrap gap-2" aria-label="Quick replies">
          {presets.data?.map((p) => (
            <button
              key={p.id}
              type="button"
              disabled={send.isPending}
              onClick={() => send.mutate(p.text)}
              className="h-9 rounded-full border border-outline bg-surface px-4 text-sm font-medium transition-colors hover:bg-surface-variant disabled:opacity-50"
            >
              {p.text}
            </button>
          ))}
        </div>
      )}
      <form
        className="flex flex-wrap items-center gap-3"
        onSubmit={(e) => {
          e.preventDefault();
          if (canSend(body)) send.mutate(body);
        }}
      >
        <label className="flex h-12 min-w-60 flex-1 items-center gap-2 rounded-full border border-outline bg-background px-4 focus-within:ring-2 focus-within:ring-primary">
          <span className="sr-only">Message {kidName}</span>
          <input
            value={body}
            maxLength={MESSAGE_MAX_LENGTH}
            placeholder={`Message ${kidName}`}
            onChange={(e) => typed(e.target.value)}
            className="min-w-0 flex-1 bg-transparent text-[15px] outline-none"
          />
          <span className="text-xs text-muted tabular-nums">
            {body.trim().length}/{MESSAGE_MAX_LENGTH}
          </span>
        </label>
        <label className="flex items-center gap-2 text-sm text-muted">
          <input type="checkbox" checked={question} onChange={(e) => setQuestion(e.target.checked)} className="size-4 accent-primary" />
          Ask with Yes / No buttons
        </label>
        <Button type="submit" disabled={!canSend(body) || send.isPending}>
          {send.isPending ? <Loader2 className="animate-spin" /> : <Send />}
          Send
        </Button>
      </form>
      {send.error && (
        <p role="alert" className="text-sm text-danger">
          {messageOf(send.error)}
        </p>
      )}
    </div>
  );
}

function ConversationPane({
  kidId,
  kid,
  todayKid,
  onBack,
}: {
  kidId: string;
  kid: Kid | undefined;
  todayKid: TodayKid | undefined;
  onBack: () => void;
}) {
  const auth = useAuth();
  const timeZone = (auth.status === 'signedIn' && auth.me.family?.timezone) || 'UTC';
  const me = (auth.status === 'signedIn' && auth.me.parent?.displayName) || 'You';
  const queryClient = useQueryClient();
  const view = useQuery({
    queryKey: ['conversation', kidId],
    queryFn: () => fetchConversation(kidId),
    refetchInterval: 30_000,
  });
  const endRef = useRef<HTMLDivElement>(null);
  const kidName = kid?.name ?? 'Kid';
  // What is shown: the newest page, with whatever Show older loaded kept above it across refreshes.
  const [shown, setShown] = useState<ConversationView | null>(null);
  useEffect(() => {
    if (view.data) setShown((prev) => mergeNewest(prev, view.data));
  }, [view.data]);
  const older = useMutation({
    mutationFn: (before: string) => fetchOlder(kidId, before),
    onSuccess: (page) => setShown((prev) => (prev ? withOlder(prev, page) : prev)),
  });

  // Opening a conversation means a parent has seen every message in it (docs/SPEC.md §12.13).
  useEffect(() => {
    void markKidSeen(kidId).then((n) => {
      if (n > 0) {
        void queryClient.invalidateQueries({ queryKey: ['conversations'] });
        void queryClient.invalidateQueries({ queryKey: ['conversation', kidId] });
      }
    });
  }, [kidId, queryClient, view.dataUpdatedAt]);

  // To the newest message when one arrives; Show older adds above it, so it does not jump.
  const newestId = shown?.messages.at(-1)?.id;
  useEffect(() => {
    endRef.current?.scrollIntoView({ block: 'end' });
  }, [newestId]);

  const now = new Date();
  const items = shown ? conversationItems(shown, now, timeZone) : [];
  const status = statusLine(todayKid);

  return (
    <section aria-label={`Conversation with ${kidName}`} className="flex min-h-[620px] flex-col overflow-hidden rounded-2xl bg-surface">
      <header className="flex items-center gap-3 border-b border-outline px-4 py-3">
        <Button variant="ghost" size="icon" aria-label="Back to Messages" className="min-[900px]:hidden" onClick={onBack}>
          <ArrowLeft />
        </Button>
        <Avatar kid={kid} name={kidName} />
        <div className="min-w-0">
          <p className="font-semibold">{kidName}</p>
          {status && <p className="truncate text-xs text-muted">{status}</p>}
        </div>
      </header>
      <div className="flex max-h-[60vh] min-h-80 flex-1 flex-col gap-2 overflow-y-auto bg-background p-4">
        {view.isError && !view.data ? (
          <div className="m-auto flex flex-col items-center gap-3 text-center">
            <p role="alert" className="text-sm text-danger">
              {messageOf(view.error)}
            </p>
            <Button variant="outline" onClick={() => void view.refetch()}>
              <RefreshCw />
              Try again
            </Button>
          </div>
        ) : !shown ? (
          <Loader2 className="m-auto size-6 animate-spin text-muted" aria-label="Loading" />
        ) : items.length === 0 ? (
          <p className="m-auto max-w-xs text-center text-sm text-muted">
            No messages with {kidName} yet. What you send shows on {kidName}'s devices, even when they are locked.
          </p>
        ) : (
          <div className="mt-auto flex flex-col gap-2">
            {shown.olderBefore && (
              <Button
                variant="ghost"
                size="sm"
                className="self-center"
                disabled={older.isPending}
                onClick={() => shown.olderBefore && older.mutate(shown.olderBefore)}
              >
                {older.isPending ? <Loader2 className="animate-spin" /> : null}
                Show older messages
              </Button>
            )}
            {older.error && (
              <p role="alert" className="self-center text-sm text-danger">
                {messageOf(older.error)}
              </p>
            )}
            {items.map((item) =>
              item.type === 'day' ? (
                <p key={item.key} className="self-center py-1 text-xs text-muted">
                  {item.text}
                </p>
              ) : item.type === 'note' ? (
                <p key={item.key} className="self-center rounded-full bg-surface-variant px-3 py-1 text-xs text-muted">
                  {item.note.text} · {whenText(item.note.at, now, timeZone)}
                </p>
              ) : (
                <Bubble key={item.key} message={item.message} me={me} kidName={kidName} timeZone={timeZone} />
              ),
            )}
            <div ref={endRef} />
          </div>
        )}
      </div>
      <Composer key={kidId} kidId={kidId} kidName={kidName} />
    </section>
  );
}

function NewMessageDialog({ open, onClose, onPick }: { open: boolean; onClose: () => void; onPick: (kidId: string) => void }) {
  const kids = useKids();
  return (
    <Dialog open={open} onOpenChange={(o) => !o && onClose()}>
      <DialogContent>
        <DialogTitle>New message</DialogTitle>
        <DialogDescription>Who is it for? Both parents see the conversation.</DialogDescription>
        <ul className="flex flex-col gap-1">
          {(kids.data ?? []).map((kid) => (
            <li key={kid.id}>
              <button
                type="button"
                onClick={() => onPick(kid.id)}
                className="flex w-full items-center gap-3 rounded-xl px-3 py-2 text-left hover:bg-surface-variant"
              >
                <Avatar kid={kid} name={kid.name} />
                <span className="font-medium">{kid.name}</span>
              </button>
            </li>
          ))}
        </ul>
      </DialogContent>
    </Dialog>
  );
}

/**
 * Inbox › Messages (docs/SPEC.md §12.13, W1): the conversations on the left, the open one on the right; below 900 px
 * one pane at a time.
 */
export function MessagesPanel({ kidId, onOpen }: { kidId: string | undefined; onOpen: (kidId: string | undefined) => void }) {
  const auth = useAuth();
  const timeZone = (auth.status === 'signedIn' && auth.me.family?.timezone) || 'UTC';
  const conversations = useConversations();
  const kids = useKids();
  const today = useToday();
  const [picking, setPicking] = useState(false);
  const now = new Date();
  const kidById = new Map((kids.data ?? []).map((k) => [k.id, k]));
  const list = conversations.data ?? [];

  return (
    <div className="grid gap-4 min-[900px]:grid-cols-[340px_minmax(0,1fr)]">
      <Card className={cn('self-start', kidId && 'max-[899px]:hidden')}>
        <CardContent className="flex flex-col gap-2 p-2">
          <Button variant="outline" size="sm" className="m-2 self-start" onClick={() => setPicking(true)}>
            <Plus />
            New message
          </Button>
          {conversations.isError && !conversations.data ? (
            <div className="flex flex-col items-center gap-3 py-8 text-center">
              <p role="alert" className="text-sm text-danger">
                {messageOf(conversations.error)}
              </p>
              <Button variant="outline" size="sm" onClick={() => void conversations.refetch()}>
                <RefreshCw />
                Try again
              </Button>
            </div>
          ) : !conversations.data ? (
            <div className="h-40 animate-pulse rounded-xl bg-surface-variant/50" aria-label="Loading" />
          ) : list.length === 0 ? (
            <div className="flex flex-col items-center gap-2 px-4 py-10 text-center">
              <MessageCircle className="size-6 text-muted" />
              <p className="font-medium">No messages yet</p>
              <p className="text-sm text-muted">When a kid writes to you, or you write to them, it shows here.</p>
            </div>
          ) : (
            <ul>
              {list.map((c) => (
                <ConversationRow
                  key={c.kidId}
                  conversation={c}
                  kid={kidById.get(c.kidId)}
                  active={c.kidId === kidId}
                  now={now}
                  timeZone={timeZone}
                  onOpen={() => onOpen(c.kidId)}
                />
              ))}
            </ul>
          )}
        </CardContent>
      </Card>
      {kidId ? (
        <ConversationPane
          key={kidId}
          kidId={kidId}
          kid={kidById.get(kidId)}
          todayKid={today.data?.kids.find((k) => k.id === kidId)}
          onBack={() => onOpen(undefined)}
        />
      ) : (
        <div className="hidden min-h-[620px] items-center justify-center rounded-2xl border border-dashed border-outline text-sm text-muted min-[900px]:flex">
          Pick a conversation, or start a new message.
        </div>
      )}
      <NewMessageDialog
        open={picking}
        onClose={() => setPicking(false)}
        onPick={(id) => {
          setPicking(false);
          onOpen(id);
        }}
      />
    </div>
  );
}
