import { Avatar } from './Avatar'
import { NameForm } from './NameForm'

export function Start({ onName }: { onName: (name: string) => void }) {
  return (
    <section className="start">
      <div className="parade">
        {['ana#1000', 'ana#1001', 'ana#1002', 'ana#1003', 'ana#1004', 'ana#1005'].map((id) =>
          <Avatar key={id} userId={id} size={48} />)}
      </div>
      <NameForm label="What is your name?" button="START" onName={onName} />
      <p className="small">Do not write anything private: this is a public demo.</p>
    </section>
  )
}
