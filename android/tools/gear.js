document.documentElement.dataset.theme=location.search.slice(1)
window.ridgeBack=()=>{
 if(viewer.open)viewer.close()
 else if(state.view!=='home')back()
 else return false
 return true
}
