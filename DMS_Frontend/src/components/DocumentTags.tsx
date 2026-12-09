import { useEffect, useState } from 'react'
import type { FormEvent } from 'react'

import { ApiError, assignTag, createTag, listTags, removeTag } from '../lib/api'
import type { TagResponse } from '../types'
import { Alert, AlertDescription } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'

interface DocumentTagsProps {
  documentId: number
  initialTags: TagResponse[]
}

export default function DocumentTags({ documentId, initialTags }: DocumentTagsProps) {
  const [assigned, setAssigned] = useState(initialTags)
  const [available, setAvailable] = useState<TagResponse[]>([])
  const [selected, setSelected] = useState('')
  const [name, setName] = useState('')
  const [loading, setLoading] = useState(true)
  const [pending, setPending] = useState(false)
  const [error, setError] = useState('')
  const [loadAttempt, setLoadAttempt] = useState(0)
  const unassigned = available.filter((tag) => !assigned.some((entry) => entry.id === tag.id))

  useEffect(() => {
    let active = true
    listTags()
      .then((tags) => {
        if (active) setAvailable(tags)
      })
      .catch(() => {
        if (active) setError('Could not load available tags.')
      })
      .finally(() => {
        if (active) setLoading(false)
      })
    return () => { active = false }
  }, [loadAttempt])

  async function changeTags(action: () => Promise<void>, failure: string) {
    setPending(true)
    setError('')
    try {
      await action()
    } catch (err) {
      setError(err instanceof ApiError && err.status === 409 ? 'A tag with this name already exists.' : failure)
    } finally {
      setPending(false)
    }
  }

  function handleCreate(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!name.trim()) return
    void changeTags(async () => {
      const tag = await createTag(name.trim())
      setAvailable((tags) => [...tags, tag].sort((a, b) => a.name.localeCompare(b.name)))
      setSelected(String(tag.id))
      setName('')
    }, 'Could not create the tag.')
  }

  function handleAssign() {
    const tag = unassigned.find((entry) => String(entry.id) === selected)
    if (!tag) return
    void changeTags(async () => {
      await assignTag(documentId, tag.id)
      setAssigned((tags) => [...tags, tag].sort((a, b) => a.name.localeCompare(b.name)))
      setSelected('')
    }, 'Could not assign the tag.')
  }

  function handleRemove(tag: TagResponse) {
    void changeTags(async () => {
      await removeTag(documentId, tag.id)
      setAssigned((tags) => tags.filter((entry) => entry.id !== tag.id))
    }, 'Could not remove the tag.')
  }

  return (
    <Card>
      <CardHeader>
        <CardTitle>Tags</CardTitle>
      </CardHeader>
      <CardContent className="flex flex-col gap-4">
        {assigned.length === 0 ? (
          <p className="text-sm text-muted-foreground">No tags assigned.</p>
        ) : (
          <ul className="flex flex-wrap gap-2">
            {assigned.map((tag) => (
              <li key={tag.id} className="max-w-full">
                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  className="h-auto max-w-full whitespace-normal"
                  aria-label={`Remove tag ${tag.name}`}
                  disabled={pending || loading}
                  onClick={() => handleRemove(tag)}
                >
                  <span className="min-w-0 break-all">{tag.name}</span>
                  <span aria-hidden="true">×</span>
                </Button>
              </li>
            ))}
          </ul>
        )}
        {error && (
          <Alert variant="destructive">
            <AlertDescription>{error}</AlertDescription>
          </Alert>
        )}
        {error === 'Could not load available tags.' && (
          <Button
            type="button"
            variant="outline"
            disabled={loading}
            onClick={() => {
              setLoading(true)
              setError('')
              setLoadAttempt((attempt) => attempt + 1)
            }}
          >
            Retry loading tags
          </Button>
        )}
        <div className="flex flex-col gap-2">
          <Label htmlFor="document-tag">Available tags</Label>
          <div className="flex gap-2">
            <select
              id="document-tag"
              className="h-8 min-w-0 flex-1 rounded-md border bg-background px-2 text-sm"
              value={selected}
              disabled={pending || loading || unassigned.length === 0}
              onChange={(event) => setSelected(event.target.value)}
            >
              <option value="">{loading ? 'Loading…' : 'Choose a tag'}</option>
              {unassigned.map((tag) => <option key={tag.id} value={tag.id}>{tag.name}</option>)}
            </select>
            <Button type="button" size="sm" disabled={pending || loading || !selected} onClick={handleAssign}>
              Assign
            </Button>
          </div>
        </div>
        <form className="flex flex-col gap-2" onSubmit={handleCreate}>
          <Label htmlFor="new-tag">New tag</Label>
          <div className="flex gap-2">
            <Input
              id="new-tag"
              maxLength={255}
              required
              value={name}
              disabled={pending || loading}
              onChange={(event) => setName(event.target.value)}
            />
            <Button type="submit" size="sm" variant="outline" disabled={pending || loading || !name.trim()}>
              Create
            </Button>
          </div>
        </form>
      </CardContent>
    </Card>
  )
}
