const menu = document.querySelector('#menu')
const nav = document.querySelector('#nav')
menu.hidden = false
function toggle(open) {
  menu.setAttribute('aria-expanded', String(open))
}
menu.onclick = () => toggle(menu.getAttribute('aria-expanded') !== 'true')
nav.onclick = () => toggle(false)
document.addEventListener('keydown', event => {
  if (event.key === 'Escape' && menu.getAttribute('aria-expanded') === 'true') {
    toggle(false)
    menu.focus()
  }
})

const frames = [...document.querySelectorAll('.gallery a')]
const choices = document.querySelector('.choices')
const viewer = document.querySelector('dialog')
const image = viewer.querySelector('img')
const [previous, next] = viewer.querySelectorAll('button')
let current = 0
function select(index) {
  current = (index + frames.length) % frames.length
  frames.forEach((frame, i) => {
    frame.hidden = i !== current
    choices.children[i].setAttribute('aria-pressed', String(i === current))
  })
  const frame = frames[current]
  image.src = frame.href
  image.alt = frame.querySelector('img').alt
  viewer.querySelector('strong').textContent = frame.dataset.name
}
frames.forEach((frame, i) => {
  const button = document.createElement('button')
  button.textContent = frame.dataset.name
  button.onclick = () => select(i)
  choices.append(button)
  frame.onclick = event => {
    event.preventDefault()
    viewer.showModal()
  }
})
select(0)
previous.onclick = () => select(current - 1)
next.onclick = () => select(current + 1)
viewer.onclose = () => frames[current].focus({preventScroll:true})
for (const group of [choices, viewer]) {
  group.onkeydown = event => {
    if (!['ArrowLeft','ArrowRight'].includes(event.key)) return
    event.preventDefault()
    select(current + (event.key === 'ArrowLeft' ? -1 : 1))
    if (!viewer.open) choices.children[current].focus()
  }
}
